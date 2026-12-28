package com.iftikar.outlier.chat;

import com.iftikar.outlier.result.ApiResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import static com.iftikar.outlier.chat.ChatService.*;

@RestController
@RequestMapping("/api/v1/chats")
public class ChatController {
    private final ChatService chat;
    ChatController(ChatService chat) { this.chat = chat; }

    @GetMapping
    ApiResponse<Page<ThreadView>> inbox(@AuthenticationPrincipal String me,
            @RequestParam(required=false) Long before, @RequestParam(defaultValue="30") int size) {
        return new ApiResponse<>("SUCCESS","Inbox",chat.inbox(me,before,size));
    }

    @GetMapping("/{peerId}/messages")
    ApiResponse<History> history(@AuthenticationPrincipal String me, @PathVariable String peerId,
            @RequestParam(required=false) Long before, @RequestParam(required=false) Long after,
            @RequestParam(defaultValue="30") int size) {
        return new ApiResponse<>("SUCCESS","Messages",chat.history(me,peerId,before,after,size));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    @ResponseStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
    ApiResponse<Void> invalidNumber() {
        return new ApiResponse<>("INVALID_CHAT_REQUEST","Expected numeric cursor and size",null);
    }
}
