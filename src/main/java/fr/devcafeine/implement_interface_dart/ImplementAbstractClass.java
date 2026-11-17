package fr.devcafeine.implement_interface_dart;

import com.intellij.CommonBundle;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.PsiElementBaseIntentionAction;
import com.intellij.codeInsight.template.Template;
import com.intellij.codeInsight.template.TemplateManager;
import com.intellij.codeInspection.util.IntentionFamilyName;
import com.intellij.ide.fileTemplates.FileTemplate;
import com.intellij.ide.fileTemplates.FileTemplateUtil;
import com.intellij.lang.ASTNode;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.impl.source.tree.LeafPsiElement;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.IncorrectOperationException;
import com.jetbrains.lang.dart.DartFileType;
import com.jetbrains.lang.dart.DartTokenTypes;
import com.jetbrains.lang.dart.psi.*;
import com.jetbrains.lang.dart.util.DartClassResolveResult;
import com.jetbrains.lang.dart.util.DartResolveUtil;
import com.jetbrains.lang.dart.util.DartUrlResolver;
import fr.devcafeine.implement_interface_dart.fileTemplates.DartTemplateUtil;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.*;

public class ImplementAbstractClass extends PsiElementBaseIntentionAction implements IntentionAction {

    @Override
    public boolean startInWriteAction() {
        return false;
    }

    @Override
    public void invoke(@NotNull Project project, Editor editor, @NotNull PsiElement element) throws IncorrectOperationException {
        final DartClass dartClass = PsiTreeUtil.getParentOfType(element, DartClass.class);
        if (dartClass != null) {

            List<String> genericTypes = getGenericTypes(dartClass);

            CreateDartDialog dialog = new CreateDartDialog(project, "Implement Class", dartClass.getName() + "Impl", dartClass.getContainingFile().getVirtualFile().getParent().getCanonicalPath(), genericTypes);

            if (dialog.showAndGet()) {
                try {
                    final PsiManager psiManager = PsiManager.getInstance(project);
                    final DartUrlResolver dartUrlResolver = DartUrlResolver.getInstance(project, dartClass.getContainingFile().getVirtualFile());
                    final List<PsiElement> imports = new ArrayList<>(PsiTreeUtil.collectElementsOfType(dartClass.getParent(), DartImportStatement.class));
                    final TemplateManager templateManager = TemplateManager.getInstance(project);
                    final String className = dialog.getClassName();
                    final String dirPath = dialog.getBaseDir();
                    final Map<String, String> genericTypeMappings = dialog.getGenericTypeMappings();

                    VirtualFile virtualFile = VfsUtil.createDirectories(dirPath);
                    final PsiDirectory psiDirectory = psiManager.findDirectory(virtualFile);

                    Template template = generateTemplateImplementationAbstractClass(project, dartClass, dartUrlResolver, imports, templateManager, className, genericTypeMappings);

                    FileTemplate fileTemplate = FileTemplateUtil.createTemplate("template", "dart", template.getTemplateText(), new FileTemplate[]{});
                    if (psiDirectory != null) {
                        PsiFile createdFile = CreateDartClassFileAction.createFileFromTemplate(DartTemplateUtil.camelToSnake(className), fileTemplate, psiDirectory, "", true);
                        formatAndOpenFile(project, createdFile);

                    }

                } catch (IncorrectOperationException | IOException e) {
                    Messages.showMessageDialog(project, e.getLocalizedMessage(), CommonBundle.getErrorTitle(), Messages.getErrorIcon());
                }
            }
        }
    }

    public static List<String> getGenericTypes(DartClass dartClass) {
        List<String> result = new ArrayList<>();
        PsiElement[] children = dartClass.getChildren();

        for (PsiElement child : children) {
            if (child instanceof DartTypeParameters) {
                for (PsiElement param : child.getChildren()) {
                    if (param instanceof DartTypeParameter) {
                        PsiElement identifier = param.getFirstChild();
                        if (identifier != null) {
                            result.add(identifier.getText());
                        }
                    }
                }
            }
        }
        return result;
    }

    public static Template generateTemplateImplementationAbstractClass(Project project, DartClass dartClass, DartUrlResolver dartUrlResolver, List<PsiElement> imports, TemplateManager templateManager, String className, Map<String, String> genericTypeMappings) {
        final Template template = templateManager.createTemplate(dartClass.getClass().getName(), "Dart");

        List<String> genericReplacements = new ArrayList<>();
        List<String> originalOrder = getGenericTypes(dartClass);
        for (String key : originalOrder) {
            if (genericTypeMappings.containsKey(key)) {
                genericReplacements.add(genericTypeMappings.get(key));
            }
        }
        for (Map.Entry<String, String> entry : genericTypeMappings.entrySet()) {
            Collection<VirtualFile> dartFiles = FilenameIndex.getAllFilesByExt(project, "dart", GlobalSearchScope.projectScope(project));
            for (VirtualFile file : dartFiles) {
                String fileName = file.getNameWithoutExtension();
                if (fileName.equalsIgnoreCase(toSnakeCase(entry.getValue()))) {
                    String dartUrl = DartUrlResolver.getInstance(project, file).getDartUrlForFile(file);
                    template.addTextSegment("import '" + dartUrl + "';\n");
                    break;
                }
            }
        }

        // La classe et tous ses super-types (extends / implements / with), avec leurs génériques résolus.
        List<HierarchyEntry> hierarchy = collectHierarchy(dartClass, genericTypeMappings);

        Set<String> importLines = new LinkedHashSet<>();
        for (HierarchyEntry entry : hierarchy) {
            addImportsOf(project, entry.dartClass(), importLines);
        }
        template.addTextSegment(String.join("\n", importLines) + "\n");

        template.addTextSegment("class " + className + " implements " + dartClass.getName());
        if (!genericReplacements.isEmpty()) {
            template.addTextSegment("<" + String.join(", ", genericReplacements) + ">");
        }
        template.addTextSegment(" {\n");

        // Avec "implements", tous les membres doivent être fournis, y compris ceux des super-types.
        // On parcourt du plus dérivé au plus général : un membre redéfini n'est généré qu'une fois.
        StringBuilder templateText = new StringBuilder();
        Set<String> generated = new HashSet<>();
        for (HierarchyEntry entry : hierarchy) {
            DartClassMembers members = DartResolveUtil.getBody(entry.dartClass());
            if (members == null) continue;
            for (PsiElement member : members.getChildren()) {
                buildFunctionsText(templateText, member, entry.generics(), generated);
            }
        }
        template.addTextSegment(templateText.toString());

        template.addTextSegment("}\n");
        return template;
    }

    /** Une classe de la hiérarchie et la correspondance de ses paramètres de type vers les types concrets. */
    private record HierarchyEntry(DartClass dartClass, Map<String, String> generics) {
    }

    /**
     * Parcourt la classe et ses super-types (extends, implements, with) en largeur.
     * Les génériques sont propagés : pour "abstract class Repo<T> implements Base<T, int>" avec T -> User,
     * Base reçoit A -> User, B -> int.
     */
    private static List<HierarchyEntry> collectHierarchy(DartClass root, Map<String, String> rootGenerics) {
        List<HierarchyEntry> result = new ArrayList<>();
        Set<DartClass> visited = new HashSet<>();
        Deque<HierarchyEntry> queue = new ArrayDeque<>();
        queue.add(new HierarchyEntry(root, rootGenerics));

        while (!queue.isEmpty()) {
            HierarchyEntry entry = queue.poll();
            if (!visited.add(entry.dartClass())) continue;
            result.add(entry);

            List<DartType> superTypes = new ArrayList<>();
            if (entry.dartClass().getSuperClass() != null) superTypes.add(entry.dartClass().getSuperClass());
            superTypes.addAll(entry.dartClass().getImplementsList());
            superTypes.addAll(entry.dartClass().getMixinsList());

            for (DartType superType : superTypes) {
                DartClassResolveResult resolved = DartResolveUtil.resolveClassByType(superType);
                DartClass superClass = resolved != null ? resolved.getDartClass() : null;
                if (superClass == null || "Object".equals(superClass.getName())) continue;

                List<String> parameters = getGenericTypes(superClass);
                List<DartType> arguments = superType.getTypeArguments() != null
                        ? superType.getTypeArguments().getTypeList().getTypeList()
                        : List.of();
                Map<String, String> generics = new HashMap<>();
                for (int i = 0; i < parameters.size(); i++) {
                    String argument = i < arguments.size() ? substituteGenerics(arguments.get(i).getText(), entry.generics()) : "dynamic";
                    generics.put(parameters.get(i), argument);
                }
                queue.add(new HierarchyEntry(superClass, generics));
            }
        }
        return result;
    }

    /**
     * Ajoute l'import du fichier de la classe et recopie ses propres imports, pour que les types utilisés
     * dans les signatures (y compris celles des super-types) soient connus. Les imports relatifs
     * ('../models/user.dart') sont convertis en package: pour rester valides depuis un autre dossier.
     */
    private static void addImportsOf(Project project, DartClass dartClass, Set<String> importLines) {
        PsiFile psiFile = dartClass.getContainingFile();
        VirtualFile file = psiFile != null ? psiFile.getVirtualFile() : null;
        if (file == null) return;

        DartUrlResolver resolver = DartUrlResolver.getInstance(project, file);
        String fileUrl = resolver.getDartUrlForFile(file);
        if (fileUrl.startsWith("dart:")) {
            // Classe du SDK (Comparable, Iterable...) : "dart:core/comparable.dart" -> "dart:core" (implicite).
            String library = fileUrl.contains("/") ? fileUrl.substring(0, fileUrl.indexOf('/')) : fileUrl;
            if (!library.equals("dart:core")) importLines.add("import '" + library + "';");
            return;
        }
        importLines.add("import '" + fileUrl + "';");

        VirtualFile sourceDir = file.getParent();
        for (DartImportStatement importStatement : PsiTreeUtil.findChildrenOfType(psiFile, DartImportStatement.class)) {
            String text = importStatement.getText();
            String uri = importStatement.getUriString();
            if (sourceDir != null && !uri.startsWith("package:") && !uri.startsWith("dart:")) {
                VirtualFile target = sourceDir.findFileByRelativePath(uri);
                if (target != null) {
                    String packageUrl = resolver.getDartUrlForFile(target);
                    if (packageUrl.startsWith("package:")) {
                        text = text.replace(uri, packageUrl);
                    }
                }
            }
            importLines.add(text);
        }
    }

    /** Remplace les paramètres de type de la classe (T, E...) par les types choisis dans le dialogue. */
    private static String substituteGenerics(String text, Map<String, String> genericTypeMappings) {
        Map<String, String> mappings = new HashMap<>();
        genericTypeMappings.forEach((key, value) -> {
            if (value != null && !value.isBlank()) mappings.put(key, value);
        });
        if (mappings.isEmpty()) return text;

        // Remplacement en une passe : avec {A -> B, B -> A}, on obtient bien l'échange.
        String alternatives = String.join("|", mappings.keySet().stream().map(java.util.regex.Pattern::quote).toList());
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("\\b(" + alternatives + ")\\b").matcher(text);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(mappings.get(matcher.group(1))));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    /** Membres impossibles ou inutiles à implémenter : statiques, constructeurs, privés. */
    private static boolean isSkipped(DartComponent component) {
        if (component.isStatic() || component.isConstructor()) return true;
        DartComponentName componentName = component.getComponentName();
        return componentName == null || componentName.getName() == null || componentName.getName().startsWith("_");
    }

    private static void buildFunctionsText(StringBuilder out, PsiElement member, Map<String, String> generics, Set<String> generated) {
        if (member instanceof DartMethodDeclaration m) {
            if (isSkipped(m) || m.isOperator() || m.getFormalParameterList() == null) return;
            String name = m.getComponentName().getName();
            if (!generated.add("method:" + name)) return;
            // Signature telle qu'écrite (type de retour, nom, paramètres de type <R>, paramètres),
            // sans les modificateurs (static, external, abstract) ni les annotations.
            PsiElement first = m.getReturnType() != null ? m.getReturnType() : m.getComponentName();
            int from = first.getTextRange().getStartOffset() - m.getTextRange().getStartOffset();
            int to = m.getFormalParameterList().getTextRange().getEndOffset() - m.getTextRange().getStartOffset();
            String signature = m.getText().substring(from, to); // la liste de paramètres inclut ses parenthèses

            out.append("@override\n")
                    .append(substituteGenerics(signature, generics)).append(" {\n")
                    .append("  // TODO: implement ").append(name).append("\n")
                    .append("  throw UnimplementedError();\n")
                    .append("}\n\n");

        } else if (member instanceof DartGetterDeclaration g) {
            if (isSkipped(g)) return;
            String name = g.getComponentName().getName();
            if (!generated.add("get:" + name)) return;
            String retType = g.getReturnType() != null ? g.getReturnType().getText() + " " : "";

            out.append("@override\n")
                    .append(substituteGenerics(retType, generics)).append("get ").append(name)
                    .append(" => throw UnimplementedError();\n\n");

        } else if (member instanceof DartSetterDeclaration s) {
            if (isSkipped(s)) return;
            String name = s.getComponentName().getName();
            if (!generated.add("set:" + name)) return;
            String paramList = s.getFormalParameterList() != null ? s.getFormalParameterList().getText() : "(dynamic value)";

            out.append("@override\n")
                    .append("set ").append(name).append(substituteGenerics(paramList, generics)).append(" {\n")
                    .append("  // TODO: implement set ").append(name).append("\n")
                    .append("}\n\n");

        } else if (member instanceof DartVarDeclarationList fields) {
            // Champs (ex. "final String name;") : l'implémentation doit fournir un getter,
            // et un setter si le champ n'est pas final.
            DartVarAccessDeclaration declaration = fields.getVarAccessDeclaration();
            if (isSkipped(declaration)) return;
            String type = declaration.getType() != null ? substituteGenerics(declaration.getType().getText(), generics) : "dynamic";
            boolean readOnly = declaration.isFinal() || declaration.getText().matches("(?s).*\\bconst\\b.*");

            List<String> names = new ArrayList<>();
            names.add(declaration.getComponentName().getName());
            for (DartVarDeclarationListPart part : fields.getVarDeclarationListPartList()) {
                if (part.getComponentName() != null && part.getComponentName().getName() != null
                        && !part.getComponentName().getName().startsWith("_")) {
                    names.add(part.getComponentName().getName());
                }
            }
            for (String name : names) {
                if (generated.add("get:" + name)) {
                    out.append("@override\n")
                            .append(type).append(" get ").append(name).append(" => throw UnimplementedError();\n\n");
                }
                if (!readOnly && generated.add("set:" + name)) {
                    out.append("@override\n")
                            .append("set ").append(name).append("(").append(type).append(" value) {\n")
                            .append("  // TODO: implement set ").append(name).append("\n")
                            .append("}\n\n");
                }
            }
        }
    }


    @Override
    public boolean isAvailable(@NotNull Project project, Editor editor, @NotNull PsiElement element) {

        if (!element.getLanguage().getID().equalsIgnoreCase(DartFileType.INSTANCE.getDefaultExtension())) {
            return false;
        }
        final PsiElement id = element.getParent();
        if (id == null || id.getParent() == null) {
            return false;
        }
        final PsiElement parent = id.getParent();
        final ASTNode node = parent.getNode();
        if (node == null || node.getTreeParent() == null || node.getTreeParent().getFirstChildNode() == null || node.getTreeParent().getFirstChildNode().getPsi() == null) {
            return false;
        }
        return canBeImplemented(node.getTreeParent().getFirstChildNode().getPsi());

    }

    @NotNull
    public String getText() {
        return "Implement class";
    }

    @Override
    public @NotNull @IntentionFamilyName String getFamilyName() {
        return "Implement class";
    }

    private boolean canBeImplemented(PsiElement element) {
        if (element instanceof LeafPsiElement) {
            final IElementType elementType = ((LeafPsiElement) element).getElementType();
            if (elementType == DartTokenTypes.BASE || elementType == DartTokenTypes.FINAL || elementType == DartTokenTypes.SEALED) {
                return false;
            }
        }
        if (element.getNextSibling() != null) {
            return canBeImplemented(element.getNextSibling());
        }
        return true;
    }

    private void formatAndOpenFile(Project project, PsiFile file) {
        if (file == null) return;

        WriteCommandAction.runWriteCommandAction(project, () -> {
            CodeStyleManager.getInstance(project).reformat(file);
            FileEditorManager.getInstance(project).openFile(file.getVirtualFile(), true);
        });
    }


    private static String toSnakeCase(String input) {
        return input.replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
    }
}

