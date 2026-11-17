package fr.devcafeine.implement_interface_dart.fileTemplates;

import java.util.Locale;

public class DartTemplateUtil {

    /**
     * "user_profile", "userProfile" ou "UserProfile" -> "UserProfile".
     * La casse interne des mots est conservée (ex. "HTTPClient" reste "HTTPClient").
     */
    public static String ToUpperCamelCase(String name) {
        String[] words = name.split("[\\W_]+");
        StringBuilder builder = new StringBuilder();
        for (String word : words) {
            if (word.isEmpty()) continue;
            builder.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return builder.toString();
    }

    /**
     * "UserProfile" -> "user_profile", "HTTPClient" -> "http_client", "user_profile" -> "user_profile".
     */
    public static String camelToSnake(String name) {
        if (name == null || name.isEmpty()) return "";
        return name
                .replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2")
                .replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                .replaceAll("[\\s-]+", "_")
                .toLowerCase(Locale.ROOT);
    }

    public static String toLowerCamelCase(String name) {
        if (name == null) return "";
        String s = name.trim();
        s = s.replaceAll("[^A-Za-z0-9]+", " ");
        s = s.replaceAll("([a-z\\d])([A-Z])", "$1 $2");
        s = s.replaceAll("([A-Z]+)([A-Z][a-z])", "$1 $2");
        String[] parts = s.trim().isEmpty() ? new String[0] : s.trim().split("\\s+");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.isEmpty()) continue;
            if (i == 0) {
                b.append(p.toLowerCase(Locale.ROOT));
            } else {
                b.append(Character.toUpperCase(p.charAt(0)));
                if (p.length() > 1) b.append(p.substring(1).toLowerCase(Locale.ROOT));
            }
        }

        return b.toString().replaceAll("[^A-Za-z0-9]", "");
    }

}
