package com.flow.security;

import jakarta.servlet.http.HttpServletRequest;

public class ClientIpResolver {

    private ClientIpResolver() {}

    public static String getClientIp(HttpServletRequest request) {
        if (request == null) {
            return "0.0.0.0";
        }

        String remoteAddr = request.getRemoteAddr();
        String safeRemote = (remoteAddr != null && !remoteAddr.isBlank()) ? remoteAddr.trim() : "0.0.0.0";

        // Só confia em cabeçalhos de proxy quando a conexão direta vem de um proxy reverso confiável (loopback/Docker)
        if (!isTrustedProxy(safeRemote)) {
            return safeRemote;
        }

        // 1. X-Real-IP definido pelo Nginx ($remote_addr)
        String xRealIp = request.getHeader("X-Real-IP");
        if (xRealIp != null && !xRealIp.isBlank() && !"unknown".equalsIgnoreCase(xRealIp)) {
            return sanitizeIp(xRealIp);
        }

        // 2. X-Forwarded-For: percorre da direita para a esquerda e seleciona o IP não-confiável mais recente
        String xForwardedFor = request.getHeader("X-Forwarded-For");
        if (xForwardedFor != null && !xForwardedFor.isBlank() && !"unknown".equalsIgnoreCase(xForwardedFor)) {
            String[] ips = xForwardedFor.split(",");
            for (int i = ips.length - 1; i >= 0; i--) {
                String candidate = sanitizeIp(ips[i]);
                if (!candidate.isEmpty() && !isTrustedProxy(candidate)) {
                    return candidate;
                }
            }
        }

        return safeRemote;
    }

    private static String sanitizeIp(String rawIp) {
        String ip = rawIp.trim();
        int colonIdx = ip.indexOf(':');
        if (colonIdx > 0 && !ip.contains("::")) {
            ip = ip.substring(0, colonIdx);
        }
        return ip;
    }

    private static boolean isTrustedProxy(String ip) {
        return "127.0.0.1".equals(ip)
                || "::1".equals(ip)
                || "0:0:0:0:0:0:0:1".equals(ip)
                || ip.startsWith("172.")
                || ip.startsWith("10.")
                || ip.startsWith("192.168.");
    }
}
