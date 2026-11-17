package fr.devcafeine.implement_interface_dart;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

public class CreateBarrelFileAction extends AnAction {

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        final Project project = e.getProject();
        final VirtualFile selectedFile = e.getData(CommonDataKeys.VIRTUAL_FILE);

        if (project == null || selectedFile == null) {
            return;
        }

        PsiDirectory selectedDirectory;
        if (selectedFile.isDirectory()) {
            selectedDirectory = PsiManager.getInstance(project).findDirectory(selectedFile);
        } else {
            PsiFile psiFile = PsiManager.getInstance(project).findFile(selectedFile);
            selectedDirectory = psiFile != null ? psiFile.getContainingDirectory() : null;
        }

        if (selectedDirectory == null) {
            return;
        }

        final String barrelFileName = selectedDirectory.getName() + ".dart";
        final PsiDirectory finalSelectedDirectory = selectedDirectory;

        WriteCommandAction.runWriteCommandAction(project, () -> {
            try {
                VirtualFile barrelFile = finalSelectedDirectory.getVirtualFile().findChild(barrelFileName);
                if (barrelFile == null) {
                    barrelFile = finalSelectedDirectory.getVirtualFile().createChildData(this, barrelFileName);
                }

                List<String> exports = new ArrayList<>();
                collectDartFiles(finalSelectedDirectory, finalSelectedDirectory, barrelFileName, exports);
                Collections.sort(exports);

                try (Writer writer = new OutputStreamWriter(barrelFile.getOutputStream(this), StandardCharsets.UTF_8)) {
                    for (String export : exports) {
                        writer.write(export + "\n");
                    }
                }

            } catch (IOException ioException) {
                Messages.showErrorDialog(project, "Failed to create barrel file: " + ioException.getMessage(), "Error");
            }
        });
    }

    /** Fichiers générés par build_runner & co, qui ne doivent pas être exportés. */
    private static final List<String> GENERATED_SUFFIXES = List.of(
            ".g.dart", ".freezed.dart", ".gr.dart", ".mocks.dart", ".config.dart", ".gen.dart", ".chopper.dart");

    /** Directive "part of" en début de fichier (après d'éventuels commentaires). */
    private static final Pattern PART_OF = Pattern.compile("^\\s*part\\s+of\\b", Pattern.MULTILINE);

    private void collectDartFiles(PsiDirectory currentDirectory, PsiDirectory rootDirectory, String barrelFileName, List<String> exports) {
        // Barrel d'un sous-dossier (ex. models/models.dart) : on exporte déjà son contenu, pas lui.
        String subBarrelName = currentDirectory.equals(rootDirectory) ? barrelFileName : currentDirectory.getName() + ".dart";

        for (PsiFile psiFile : currentDirectory.getFiles()) {
            String fileName = psiFile.getName();
            if (!fileName.endsWith(".dart") || fileName.equals(subBarrelName) || isGenerated(fileName) || isPartOf(psiFile)) {
                continue;
            }
            String relativePath = VfsUtilCore.getRelativePath(psiFile.getVirtualFile(), rootDirectory.getVirtualFile());
            if (relativePath != null) {
                exports.add("export '" + relativePath + "';");
            }
        }

        for (PsiDirectory subdirectory : currentDirectory.getSubdirectories()) {
            collectDartFiles(subdirectory, rootDirectory, barrelFileName, exports);
        }
    }

    private static boolean isGenerated(String fileName) {
        return GENERATED_SUFFIXES.stream().anyMatch(fileName::endsWith);
    }

    /** Un fichier "part of" ne peut pas être exporté : il appartient à une autre bibliothèque. */
    private static boolean isPartOf(PsiFile file) {
        return PART_OF.matcher(file.getText()).find();
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        VirtualFile selectedFile = e.getData(CommonDataKeys.VIRTUAL_FILE);
        e.getPresentation().setEnabledAndVisible(project != null && selectedFile != null && (selectedFile.isDirectory() || selectedFile.getName().endsWith(".dart")));
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}
