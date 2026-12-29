package com.flow.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flow.service.TicketService;
import com.flow.service.TrelloService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

@RestController
@RequestMapping("/api/webhooks/trello")
public class TrelloWebhookController {

    private static final Logger log = LoggerFactory.getLogger(TrelloWebhookController.class);
    private static final String HMAC_SHA1 = "HmacSHA1";

    private final TicketService ticketService;
    private final TrelloService trelloService;
    private final ObjectMapper objectMapper;

    @Value("${trello.api-secret:}")
    private String trelloApiSecret;

    @Value("${trello.webhook-callback-url:}")
    private String webhookCallbackUrl;

    @Value("${trello.board-id:}")
    private String configuredBoardId;

    public TrelloWebhookController(
            TicketService ticketService,
            TrelloService trelloService,
            ObjectMapper objectMapper
    ) {
        this.ticketService = ticketService;
        this.trelloService = trelloService;
        this.objectMapper = objectMapper;
    }

    @RequestMapping(method = {RequestMethod.HEAD, RequestMethod.GET})
    public ResponseEntity<Void> verifyWebhook() {
        log.info("Handshake do Trello Webhook (HEAD/GET) recebido com sucesso.");
        return ResponseEntity.ok().build();
    }

    @PostMapping
    public ResponseEntity<String> handleWebhook(
            @RequestHeader(value = "X-Trello-Webhook", required = false) String signatureHeader,
            @RequestBody(required = false) byte[] rawBody
    ) {
        if (rawBody == null || rawBody.length == 0) {
            return ResponseEntity.badRequest().body("Payload vazio");
        }

        if (!isValidTrelloSignature(rawBody, signatureHeader)) {
            log.warn("SEGURANÇA: Webhook do Trello rejeitado por assinatura X-Trello-Webhook inválida ou ausente.");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Assinatura de webhook inválida");
        }

        JsonNode payload;
        try {
            payload = objectMapper.readTree(rawBody);
        } catch (Exception ex) {
            return ResponseEntity.badRequest().body("JSON inválido");
        }

        if (payload == null || !payload.has("action")) {
            return ResponseEntity.ok("Ignorado: Payload sem action");
        }

        try {
            JsonNode action = payload.path("action");
            JsonNode data = action.path("data");

            // Valida se o evento pertence ao board configurado (quando disponível)
            String eventBoardId = data.path("board").path("id").asText("");
            String eventBoardShortLink = data.path("board").path("shortLink").asText("");
            if (configuredBoardId != null && !configuredBoardId.isBlank()
                    && !"mock_board_id".equals(configuredBoardId)
                    && !eventBoardId.isBlank()
                    && !configuredBoardId.equals(eventBoardId)
                    && !configuredBoardId.equals(eventBoardShortLink)) {
                log.warn("SEGURANÇA: Webhook do Trello ignorado por boardId divergente.");
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Board não autorizado");
            }

            String actionType = action.path("type").asText("");

            // 1. Processamento de Comentários no Card (Trello -> Flow)
            if ("commentCard".equalsIgnoreCase(actionType)) {
                String commentText = data.path("text").asText("").trim();
                if (commentText.isEmpty()) {
                    commentText = data.path("comment").path("text").asText("").trim();
                }

                // Evita loops: ignora comentários originados pelo próprio Flow
                if (commentText.isBlank() || commentText.startsWith("**[") && commentText.contains("via Flow]:**")) {
                    return ResponseEntity.ok("Ignorado: Comentario originado pelo proprio Flow ou vazio");
                }

                String cardId = data.path("card").path("id").asText(null);
                String cardName = data.path("card").path("name").asText(null);

                boolean messageAdded = ticketService.addMessageFromTrello(cardId, cardName, commentText);
                return ResponseEntity.ok(messageAdded
                        ? "Comentario do Trello sincronizado para o chamado com sucesso"
                        : "Card ignorado: nao corresponde a nenhum chamado");
            }

            // 2. Processamento de Transição de Listas / Exclusão
            boolean isListChange = false;
            String listAfterId = null;

            if (data.has("listAfter") && data.path("listAfter").has("id")) {
                listAfterId = data.path("listAfter").path("id").asText();
                isListChange = true;
            } else if (data.has("card") && data.path("card").has("idList")) {
                listAfterId = data.path("card").path("idList").asText();
                isListChange = true;
            }

            if (isListChange && listAfterId != null) {
                String cardId = data.path("card").path("id").asText(null);
                String cardName = data.path("card").path("name").asText(null);

                // Se o card foi arrastado para a coluna 'Excluido', remove o ticket do banco
                if (trelloService.isExcluidoList(listAfterId)) {
                    boolean deleted = ticketService.deleteTicketByCard(cardId, cardName);
                    return ResponseEntity.ok(deleted ? "Chamado e mensagens excluidos via Trello" : "Card ignorado");
                }

                boolean updated = ticketService.syncStatusFromTrello(cardId, cardName, listAfterId);
                return ResponseEntity.ok(updated ? "Status atualizado com sucesso" : "Processado sem alteracao");
            }

            return ResponseEntity.ok("Acao ignorada: nao e transicao de lista nem comentario");
        } catch (Exception ex) {
            log.error("Erro ao processar webhook do Trello: {}", ex.getMessage());
            return ResponseEntity.ok("Erro capturado");
        }
    }

    private boolean isValidTrelloSignature(byte[] rawBody, String signatureHeader) {
        if (trelloApiSecret == null || trelloApiSecret.isBlank()
                || webhookCallbackUrl == null || webhookCallbackUrl.isBlank()
                || signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }

        try {
            Mac mac = Mac.getInstance(HMAC_SHA1);
            SecretKeySpec secretKeySpec = new SecretKeySpec(
                    trelloApiSecret.getBytes(StandardCharsets.UTF_8),
                    HMAC_SHA1
            );
            mac.init(secretKeySpec);
            mac.update(rawBody);
            mac.update(webhookCallbackUrl.getBytes(StandardCharsets.UTF_8));
            byte[] computedDigest = mac.doFinal();
            String expectedSignature = Base64.getEncoder().encodeToString(computedDigest);

            return MessageDigest.isEqual(
                    expectedSignature.getBytes(StandardCharsets.UTF_8),
                    signatureHeader.trim().getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception ex) {
            log.error("Erro ao validar assinatura HMAC do Trello: {}", ex.getMessage());
            return false;
        }
    }
}
