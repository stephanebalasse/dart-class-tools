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
        SelectionModel selectionModel = editor.getSelectionModel();
        return selectionModel.hasSelection();
    }

    @Override
    public void invoke(@NotNull Project project, Editor editor, PsiFile file) throws IncorrectOperationException {
        if (!isAvailable(project, editor, file)) return;

        SelectionModel selectionModel = editor.getSelectionModel();
        if (!selectionModel.hasSelection()) return;

        String selectedText = selectionModel.getSelectedText();
        if (selectedText == null || selectedText.trim().isEmpty()) return;

        String suggestedName = suggestConstName(selectedText);
        String constName = Messages.showInputDialog(project,
                "Const name (lowerCamelCase):",
                "Introduce Constant",
                Messages.getQuestionIcon(),
                suggestedName,
                null);

        if (constName == null) return;
        constName = toLowerCamelCase(constName);
        if (!constName.matches("[a-z][A-Za-z0-9]*")) {
            Messages.showErrorDialog(project, "Invalid constant name.", "Introduce Constant");
            return;
        }

        String finalConstName = constName;
        WriteCommandAction.runWriteCommandAction(project, () -> {
            Document document = editor.getDocument();
            PsiDocumentManager psiDocumentManager = PsiDocumentManager.getInstance(project);

            InsertPosition pos = findInsertPosition(file);
            int insertOffset = pos.offset;
            if (insertOffset == 0) {
                insertOffset = findInsertOffset(document.getText());
                pos = new InsertPosition(insertOffset, false, true);
            }

            CharSequence docText = document.getCharsSequence();
            String spacing;
            if (pos.afterConst) {
                spacing = needsNewLineBefore(docText, insertOffset) ? "\n" : "";
            } else if (pos.afterImports) {
                 spacing = spacingForSingleBlankLine(docText, insertOffset);
            } else {
                spacing = "";
            }

            String selectedForConst = selectedText.trim();

            int start = selectionModel.getSelectionStart();
            int end = selectionModel.getSelectionEnd();

            CharSequence fullText = document.getCharsSequence();
            String replacement = finalConstName;
            if (isInsideStringLiteral(fullText, start, end)) {
                if (!isAlreadyInInterpolation(fullText, start, end)) {
                    char prev = start > 0 ? fullText.charAt(start - 1) : '\0';
                    char next = end < fullText.length() ? fullText.charAt(end) : '\0';
                    boolean needBraces = isIdentifierChar(prev) || isIdentifierChar(next);
                    replacement = needBraces ? "${" + finalConstName + "}" : "$" + finalConstName;

                    if (selectedForConst.charAt(0) != '"' && selectedForConst.charAt(0) != '\'') {
                        selectedForConst = "'" + selectedForConst + "'";
                    }
                }
            }
            document.replaceString(start, end, replacement);

            String constLine = String.format(Locale.ROOT, "%sconst %s = %s;\n", spacing, finalConstName, selectedForConst);
            document.insertString(insertOffset, constLine);

            psiDocumentManager.commitDocument(document);
        });
    }

    @Override
    public boolean startInWriteAction() {
        return false;
    }

    private static int findInsertOffset(String text) {
        Pattern linePattern = Pattern.compile(".*?(\\R|\\z)");
        Matcher lm = linePattern.matcher(text);

        boolean foundAnyImport = false;
        int lastImportEnd = 0;

        while (lm.find()) {
            String lineWithSep = lm.group(0);
            String line = lineWithSep.replaceFirst("\\R$", "");
            String trimmed = line.trim();
            boolean isBlank = trimmed.isEmpty();
            boolean isImport = trimmed.matches("(import|export|part)\\s+.*");

            if (!foundAnyImport) {
                if (isBlank) {
                    continue;
                }
                if (isImport) {
                    foundAnyImport = true;
                    lastImportEnd = lm.end();
                    continue;
                }
                break;
            } else {
                if (isBlank) {
                    continue;
                }
                if (isImport) {
                    lastImportEnd = lm.end();
                    continue;
                }
                break;
            }
        }
        return foundAnyImport ? lastImportEnd : 0;
    }

    private static String suggestConstName(String selectedText) {
        String t = selectedText.trim();
        if (t.startsWith("\"") && t.endsWith("\"")) {
            t = t.substring(1, t.length() - 1);
        } else if (t.startsWith("'") && t.endsWith("'")) {
            t = t.substring(1, t.length() - 1);
        }
        if (t.isEmpty()) return "newConstant";
        String camel = toLowerCamelCase(t);
        if (camel.matches("[0-9].*")) {
            camel = "c" + camel;
        }
        return camel;
    }

    private static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean isInsideStringLiteral(CharSequence text, int start, int end) {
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

    private static boolean isAlreadyInInterpolation(CharSequence text, int start, int end) {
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
                            || trimmed.startsWith("@") && trimmed.contains("\nconst ");

            if (trimmed.startsWith("class ")
                    || trimmed.startsWith("mixin ")
                    || trimmed.startsWith("enum ")
                    || trimmed.startsWith("extension ")
                    || trimmed.startsWith("typedef ")
                    || trimmed.startsWith("library ")
                    || trimmed.startsWith("part of ")) {
            } else if (isTopLevelConst) {
                lastConst = child;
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
}
