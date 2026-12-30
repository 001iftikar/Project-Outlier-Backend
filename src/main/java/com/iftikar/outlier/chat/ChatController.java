package com.iftikar.outlier.chat;

import com.iftikar.outlier.cache.ConditionalGet;
import com.iftikar.outlier.cache.ConditionalGet.Resource;
import com.iftikar.outlier.result.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import static com.iftikar.outlier.chat.ChatService.*;

@RestController
@RequestMapping("/api/v1/chats")
public class ChatController {
    private final ConditionalGet conditional;
    private final ChatService chat;
    ChatController(ChatService chat, ConditionalGet conditional) {
        this.chat = chat;
        this.conditional = conditional;
    }

    @GetMapping
    ResponseEntity<ApiResponse<Page<ThreadView>>> inbox(@AuthenticationPrincipal String me,
            @RequestParam(required=false) Long before, @RequestParam(defaultValue="30") int size) {
        return conditional.read(Resource.INBOX, me, null, () -> ChatService.validate(size, before),
                () -> new ApiResponse<>("SUCCESS", "Inbox", chat.inbox(me, before, size)), before, size);
    }

    @GetMapping("/{peerId}/messages")
    ResponseEntity<ApiResponse<History>> history(@AuthenticationPrincipal String me, @PathVariable String peerId,
            @RequestParam(required=false) Long before, @RequestParam(required=false) Long after,
            @RequestParam(defaultValue="30") int size) {
        return conditional.read(Resource.HISTORY, me, peerId,
                () -> chat.validateHistory(me, peerId, before, after, size),
                () -> new ApiResponse<>("SUCCESS", "Messages", chat.history(me, peerId, before, after, size)),
                before, after, size);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    @ResponseStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
    ApiResponse<Void> invalidNumber() {
        return new ApiResponse<>("INVALID_CHAT_REQUEST","Expected numeric cursor and size",null);
    }
}
