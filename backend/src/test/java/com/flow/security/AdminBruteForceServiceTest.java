package com.flow.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class AdminBruteForceServiceTest {

    private AdminBruteForceService bruteForceService;

    @BeforeEach
    void setUp() {
        bruteForceService = new AdminBruteForceService();
    }

    @Test
    @DisplayName("Deve retornar 401 genérico sem vazar contagem de tentativas restantes")
    void testFailedAttemptReturnsGeneric401() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                bruteForceService.recordFailedAttempt("10.0.0.1")
        );
        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
        assertEquals("Chave de acesso administrativo inválida.", ex.getReason());
    }

    @Test
    @DisplayName("Deve bloquear IP por 15 minutos e retornar 429 após 5 falhas")
    void testBlocksIpAfterMaxFailedAttempts() {
        String ip = "10.0.0.2";

        for (int i = 0; i < 4; i++) {
            assertThrows(ResponseStatusException.class, () -> bruteForceService.recordFailedAttempt(ip));
        }

        // 5ª tentativa: bloqueio imediato
        ResponseStatusException ex5 = assertThrows(ResponseStatusException.class, () ->
                bruteForceService.recordFailedAttempt(ip)
        );
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex5.getStatusCode());
        assertTrue(ex5.getReason().contains("15 minutos"));

        // Próxima chamada é rejeitada pelo checkIpBlocked
        ResponseStatusException exBlocked = assertThrows(ResponseStatusException.class, () ->
                bruteForceService.checkIpBlocked(ip)
        );
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, exBlocked.getStatusCode());
        assertTrue(exBlocked.getReason().contains("bloqueado temporariamente"));
    }

    @Test
    @DisplayName("Deve resetar tentativas falhas após sucesso de autenticação")
    void testResetsAttemptsOnSuccess() {
        String ip = "10.0.0.3";
        for (int i = 0; i < 4; i++) {
            assertThrows(ResponseStatusException.class, () -> bruteForceService.recordFailedAttempt(ip));
        }

        bruteForceService.recordSuccessfulAttempt(ip);

        // Após reset, a próxima falha não deve bloquear (401, não 429)
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                bruteForceService.recordFailedAttempt(ip)
        );
        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
    }
}
