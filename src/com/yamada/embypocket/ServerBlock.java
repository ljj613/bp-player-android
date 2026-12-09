package com.yamada.embypocket;

/**
 * Compatibility shim for the former server blocklist.
 *
 * Server addresses are no longer rejected.  The class and methods remain so older call sites can
 * keep using the same validation flow without special cases.
 */
final class ServerBlock {

    private ServerBlock() {
    }

    static String message() {
        return "";
    }

    /** Server blocking has been disabled; every address is allowed. */
    static boolean blocked(String address) {
        return false;
    }

    static boolean blocked(Server server) {
        return server != null && blocked(server.url);
    }

    /** Normalizes an address to its host for callers that used the old blocklist helper. */
    static String hostOf(String address) {
        if (address == null) return "";
        String value = address.trim().toLowerCase(java.util.Locale.US);
        int scheme = value.indexOf("://");
        if (scheme >= 0) value = value.substring(scheme + 3);
        int slash = value.indexOf('/');
        if (slash >= 0) value = value.substring(0, slash);
        int at = value.lastIndexOf('@');
        if (at >= 0) value = value.substring(at + 1);
        int colon = value.lastIndexOf(':');
        if (colon >= 0 && value.indexOf(']') < colon) value = value.substring(0, colon);
        while (value.endsWith(".")) value = value.substring(0, value.length() - 1);
        return value;
    }

}
