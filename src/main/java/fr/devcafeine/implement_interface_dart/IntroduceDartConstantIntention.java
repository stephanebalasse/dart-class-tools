package fr.devcafeine.implement_interface_dart;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.util.IntentionFamilyName;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.util.IncorrectOperationException;
import com.jetbrains.lang.dart.DartFileType;
import org.jetbrains.annotations.NotNull;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static fr.devcafeine.implement_interface_dart.fileTemplates.DartTemplateUtil.toLowerCamelCase;

public class IntroduceDartConstantIntention implements IntentionAction {

    private static final Pattern DIRECTIVE_PATTERN = Pattern.compile("(import|export|part)\\s+.*");
    private static final Pattern LINE_PATTERN = Pattern.compile(".*?(\\R|\\z)");
    private static final String IDENTIFIER_REGEX = "[a-z][A-Za-z0-9]*";

    @Override
    public @NotNull String getText() {
        return "Introduce constant";
    }

    @Override
    public @NotNull @IntentionFamilyName String getFamilyName() {
        return "Introduce constant";
    }

    @Override
    public boolean isAvailable(@NotNull Project project, Editor editor, PsiFile file) {
        if (file == null || editor == null) return false;
        if (!file.getFileType().getDefaultExtension().equals(DartFileType.INSTANCE.getDefaultExtension())) return false;
        return editor.getSelectionModel().hasSelection();
    }

    @Override
    public void invoke(@NotNull Project project, Editor editor, PsiFile file) throws IncorrectOperationException {
        if (!isAvailable(project, editor, file)) return;

        SelectionModel selectionModel = editor.getSelectionModel();
        if (!selectionModel.hasSelection()) return;

        String selectedText = selectionModel.getSelectedText();
        if (selectedText == null || selectedText.trim().isEmpty()) return;

        String suggestedName = suggestLowerCamelConstName(selectedText);
        String inputName = Messages.showInputDialog(
                project,
                "Const name (lowerCamelCase):",
                "Introduce Constant",
                Messages.getQuestionIcon(),
                suggestedName,
                null
        );
        String constName = validateAndNormalizeConstName(project, inputName);
        if (constName == null) return;

        WriteCommandAction.runWriteCommandAction(project, () -> {
            Document document = editor.getDocument();
            PsiDocumentManager psiDocumentManager = PsiDocumentManager.getInstance(project);

            InsertPosition pos = findInsertPosition(file);
            int insertOffset = pos.offset;
            if (insertOffset == 0) {
                insertOffset = findInsertOffsetAfterDirectives(document.getText());
                pos = new InsertPosition(insertOffset, false, true);
            }

            CharSequence docText = document.getCharsSequence();
            String spacing = pos.afterConst
                    ? (needsNewLineBefore(docText, insertOffset) ? "\n" : "")
                    : (pos.afterImports ? spacingForSingleBlankLine(docText, insertOffset) : "");

            SelectionInfo info = analyzeSelection(selectionModel, document);
            boolean insideString = isSelectionInsideStringLiteral(docText, info.start(), info.end());

            // Texte sélectionné à l'intérieur d'une chaîne : la constante est une chaîne.
            // Sinon on garde l'expression telle quelle (42, true, Duration(seconds: 3)...).
            String value = insideString ? cleanupSelectedLiteral(selectedText) : stripConstKeyword(selectedText.trim());
            String keyword = insideString || isConstExpression(selectedText.trim()) ? "const" : "final";

            String replacement = computeInterpolationReplacement(docText, info.start(), info.end(), constName, value);

            document.replaceString(info.start(), info.end(), replacement);
            String constLine = String.format(Locale.ROOT, "%s%s %s = %s;%s", spacing, keyword, constName, value, pos.afterImports ?
                    "\n" : "");
            document.insertString(insertOffset, constLine);

            psiDocumentManager.commitDocument(document);
        });
    }

    @Override
    public boolean startInWriteAction() {
        return false;
    }

    private static int findInsertOffsetAfterDirectives(String text) {
        Matcher lm = LINE_PATTERN.matcher(text);
        boolean foundAnyImport = false;
        int lastImportEnd = 0;
        while (lm.find()) {
            String lineWithSep = lm.group(0);
            String line = lineWithSep.replaceFirst("\\R$", "");
            String trimmed = line.trim();
            boolean isBlank = trimmed.isEmpty();
            boolean isImport = DIRECTIVE_PATTERN.matcher(trimmed).matches();
            if (!foundAnyImport) {
                if (isBlank) continue;
                if (isImport) {
                    foundAnyImport = true;
                    lastImportEnd = lm.end();
                    continue;
                }
                break;
            } else {
                if (isBlank) continue;
                if (isImport) {
                    lastImportEnd = lm.end();
                    continue;
                }
                break;
            }
        }
        return foundAnyImport ? lastImportEnd : 0;
    }

    private static String suggestLowerCamelConstName(String selectedText) {
        String t = cleanupSelectedLiteral(selectedText);
        if (t.isEmpty()) return "newConstant";
        String camel = toLowerCamelCase(t);
        if (camel.matches("[0-9].*")) {
            camel = "c" + camel;
        }
        return camel;
    }

    private static String validateAndNormalizeConstName(Project project, String input) {
        if (input == null) return null;
        String normalized = toLowerCamelCase(input);
        if (!normalized.matches(IDENTIFIER_REGEX)) {
            Messages.showErrorDialog(project, "Invalid constant name.", "Introduce Constant");
            return null;
        }
        return normalized;
    }

    private static final Pattern NUMBER_LITERAL = Pattern.compile("-?(\\d+(\\.\\d+)?([eE][+-]?\\d+)?|0[xX][0-9a-fA-F]+)");
    private static final Pattern SIMPLE_STRING_LITERAL = Pattern.compile("r?('[^'$]*'|\"[^\"$]*\")");

    /**
     * Expressions qu'on peut sans risque déclarer "const" : nombres, booléens, null, chaînes sans interpolation,
     * et expressions déjà préfixées par "const". Le reste (appels, variables...) est déclaré "final",
     * qui compile toujours.
     */
    private static boolean isConstExpression(String expression) {
        return NUMBER_LITERAL.matcher(expression).matches()
                || expression.equals("true") || expression.equals("false") || expression.equals("null")
                || SIMPLE_STRING_LITERAL.matcher(expression).matches()
                || expression.startsWith("const ");
    }

    /** "const Duration(seconds: 3)" -> "Duration(seconds: 3)" : le mot-clé passe sur la déclaration. */
    private static String stripConstKeyword(String expression) {
        return expression.startsWith("const ") ? expression.substring("const ".length()).trim() : expression;
    }

    private static String cleanupSelectedLiteral(String raw) {
        String trimmedText = raw.trim();
        if ((trimmedText.startsWith("\"") && trimmedText.endsWith("\"")) || (trimmedText.startsWith("'") && trimmedText.endsWith("'"))) {
            return trimmedText;
        }
        return "\"" + trimmedText.replace("\"", "\\\"") + "\"";
    }

    private static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean isSelectionInsideStringLiteral(CharSequence text, int start, int end) {
        int lineStart = lastIndexOfLineBreak(text, start - 1) + 1;
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = lineStart; i < start; i++) {
            char ch = text.charAt(i);
            if (ch == '\\') { // skip escaped next char
                i++;
                continue;
            }
            if (ch == '\'') {
                if (!inDouble) inSingle = !inSingle;
            } else if (ch == '"') {
                if (!inSingle) inDouble = !inDouble;
            }
        }
        return inSingle || inDouble;
    }

    private static int lastIndexOfLineBreak(CharSequence text, int from) {
        for (int i = from; i >= 0; i--) {
            char ch = text.charAt(i);
            if (ch == '\n' || ch == '\r') return i;
        }
        return -1;
    }

    private static boolean isSelectionAlreadyInterpolated(CharSequence text, int start, int end) {
        if (start > 0 && text.charAt(start - 1) == '$') return true;
        int searchStart = Math.max(0, start - 200);
        for (int i = start - 2; i >= searchStart; i--) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') break;
            if (c == '$' && i + 1 < text.length() && text.charAt(i + 1) == '{') {
                int close = indexOfChar(text, end, Math.min(text.length(), end + 500));
                return close != -1;
            }
        }
        return false;
    }

    private static int indexOfChar(CharSequence text, int from, int toExclusive) {
        for (int i = from; i < toExclusive; i++) {
            if (text.charAt(i) == '}') return i;
        }
        return -1;
    }

    private record InsertPosition(int offset, boolean afterConst, boolean afterImports) {
    }

    private static @NotNull InsertPosition findInsertPosition(@NotNull PsiFile file) {
        com.intellij.psi.PsiElement lastConst = null;
        com.intellij.psi.PsiElement lastDirective = null;

        for (com.intellij.psi.PsiElement child = file.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof com.intellij.psi.PsiWhiteSpace) continue;
            String text = child.getText();
            if (text == null) continue;

            String trimmed = text.trim();
            if (trimmed.isEmpty()) continue;

            boolean isDirective =
                    child instanceof com.jetbrains.lang.dart.psi.DartImportStatement
                            || child instanceof com.jetbrains.lang.dart.psi.DartExportStatement
                            || child instanceof com.jetbrains.lang.dart.psi.DartPartStatement
                            || trimmed.startsWith("import ")
                            || trimmed.startsWith("export ")
                            || trimmed.startsWith("part ");

            if (isDirective) {
                lastDirective = child;
                continue;
            }
            boolean isTopLevelConst =
                    trimmed.startsWith("const ")
                            || trimmed.startsWith("@") && trimmed.contains("const ");

            if (!trimmed.startsWith("class ")
                    && !trimmed.startsWith("mixin ")
                    && !trimmed.startsWith("enum ")
                    && !trimmed.startsWith("extension ")
                    && !trimmed.startsWith("typedef ")
                    && !trimmed.startsWith("library ")
                    && !trimmed.startsWith("part of ")) {
                if (isTopLevelConst) {
                    lastConst = child;
                }
            }
        }

        if (lastConst != null) {
            return new InsertPosition(lastConst.getTextRange().getEndOffset() + 1, true, false);
        }
        if (lastDirective != null) {
            return new InsertPosition(lastDirective.getTextRange().getEndOffset() + 1, false, true);
        }
        return new InsertPosition(0, false, false);
    }

    private static boolean needsNewLineBefore(CharSequence text, int offset) {
        if (offset <= 0 || offset > text.length()) return true;
        char prev = text.charAt(offset - 1);
        return !(prev == '\n' || prev == '\r');
    }

    private static String spacingForSingleBlankLine(CharSequence text, int offset) {
        int i = offset - 1;
        int nlCount = 0;
        while (i >= 0) {
            char c = text.charAt(i);
            if (c == '\n') {
                nlCount++;
                i--;
                continue;
            } else if (c == '\r') {
                i--;
                continue;
            }
            break;
        }
        if (nlCount >= 2) return "";
        if (nlCount == 1) return "\n";
        return "\n\n";
    }

    private static SelectionInfo analyzeSelection(SelectionModel selectionModel, Document document) {
        int start = selectionModel.getSelectionStart();
        int end = selectionModel.getSelectionEnd();
        CharSequence fullText = document.getCharsSequence();
        String text = fullText.subSequence(start, end).toString();
        return new SelectionInfo(start, end, text);
    }

    private static String computeInterpolationReplacement(CharSequence fullText, int start, int end, String constName, String selectedForConst) {
        String replacement = constName;
        if (isSelectionInsideStringLiteral(fullText, start, end) && !isSelectionAlreadyInterpolated(fullText, start, end)) {
            char prev = start > 0 ? fullText.charAt(start - 1) : '\0';
            char next = end < fullText.length() ? fullText.charAt(end) : '\0';
            boolean needBraces = isIdentifierChar(prev) || isIdentifierChar(next);
            replacement = needBraces ? "${" + constName + "}" : "$" + constName;
        }
        return replacement;
    }

    private record SelectionInfo(int start, int end, String text) {
    }
}
