package com.example.blackjack.controller;

import com.example.blackjack.domain.Action;
import com.example.blackjack.domain.AiLevel;
import com.example.blackjack.entity.User;
import com.example.blackjack.multi.Room;
import com.example.blackjack.multi.RoomService;
import com.example.blackjack.service.UserService;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 「みんなで遊ぶ」を担当（ロビー画面・部屋の画面・部屋のAjax）
//
// 部屋の画面（room.html）は multi.js が1秒ごとに /multi/api/room/{id}/state を呼び、
// 返ってきたJSONで画面を描き直す（ポーリング）。ほかの人の行動も、これで画面に反映される
@Controller
@RequestMapping("/multi")
public class MultiController {

    private final RoomService roomService;
    private final UserService userService;

    public MultiController(RoomService roomService, UserService userService) {
        this.roomService = roomService;
        this.userService = userService;
    }

    // =========================================================
    // ロビー画面
    // =========================================================
    @GetMapping
    public String lobby(Principal principal, Model model) {
        User user = userService.findByEmail(principal.getName());
        model.addAttribute("rooms", roomSummaries());
        model.addAttribute("currentRoom", roomService.roomOf(user.getUserId())); // 今いる部屋（戻る用）
        return "lobby";
    }

    // 部屋を作る → そのまま部屋へ
    @PostMapping("/create")
    public String create(@RequestParam(defaultValue = "") String name,
                         Principal principal, RedirectAttributes redirectAttributes) {
        User user = userService.findByEmail(principal.getName());
        if (user.getChips() <= 0) {
            redirectAttributes.addFlashAttribute("error", "チップがありません。ホームで初期額に戻してください");
            return "redirect:/multi";
        }
        // 空いた席に座るAIは、いつも「つよい」
        Room room = roomService.create(name, AiLevel.HARD, user.getUserId(), user.getUserName(), user.getChips());
        return "redirect:/multi/room/" + room.getId();
    }

    // 部屋番号で入る
    @PostMapping("/join")
    public String join(@RequestParam String code, RedirectAttributes redirectAttributes) {
        String id = code.trim();
        if (!id.matches("\\d{4}")) {
            redirectAttributes.addFlashAttribute("error", "部屋番号は4桁の数字で入力してください");
            return "redirect:/multi";
        }
        return "redirect:/multi/room/" + id;
    }

    // =========================================================
    // 部屋の画面
    // =========================================================
    @GetMapping("/room/{id}")
    public String room(@PathVariable String id, Principal principal, Model model,
                       RedirectAttributes redirectAttributes) {
        User user = userService.findByEmail(principal.getName());
        if (user.getChips() <= 0 && !id.equals(roomService.roomOf(user.getUserId()))) {
            redirectAttributes.addFlashAttribute("error", "チップがありません。ホームで初期額に戻してください");
            return "redirect:/multi";
        }
        String error = roomService.join(id, user.getUserId(), user.getUserName(), user.getChips());
        if (error != null) {
            redirectAttributes.addFlashAttribute("error", error);
            return "redirect:/multi";
        }
        model.addAttribute("roomId", id);
        return "room";
    }

    // 部屋を出る → ロビーへ
    @PostMapping("/room/{id}/leave")
    public String leave(Principal principal) {
        User user = userService.findByEmail(principal.getName());
        roomService.leave(user.getUserId());
        return "redirect:/multi";
    }

    // =========================================================
    // Ajax
    // =========================================================

    // 【Ajax】部屋の一覧（ロビー画面が数秒ごとに呼ぶ）
    @GetMapping("/api/rooms")
    @ResponseBody
    public List<Map<String, Object>> apiRooms() {
        return roomSummaries();
    }

    // 【Ajax】部屋の今の状態
    @GetMapping("/api/room/{id}/state")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> apiState(@PathVariable String id, Principal principal) {
        User user = userService.findByEmail(principal.getName());
        Room room = roomService.get(id);
        if (room == null) {
            return ResponseEntity.status(404).body(Map.of("error", "部屋がなくなりました"));
        }
        long now = System.currentTimeMillis();
        room.touch(user.getUserId(), now); // 「まだ画面を開いているよ」と伝える
        room.tick(now);
        return ResponseEntity.ok(room.view(user.getUserId(), now));
    }

    // 【Ajax】ベット
    @PostMapping("/api/room/{id}/bet")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> apiBet(@PathVariable String id, @RequestParam int amount,
                                                      Principal principal) {
        User user = userService.findByEmail(principal.getName());
        Room room = roomService.get(id);
        if (room == null) {
            return ResponseEntity.status(404).body(Map.of("error", "部屋がなくなりました"));
        }
        long now = System.currentTimeMillis();
        String error = room.bet(user.getUserId(), amount, now);
        return reply(room, user, error, now);
    }

    // 【Ajax】チップが0の時に、部屋の中で初期額に戻す
    @PostMapping("/api/room/{id}/reset")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> apiReset(@PathVariable String id, Principal principal) {
        User user = userService.findByEmail(principal.getName());
        Room room = roomService.get(id);
        if (room == null) {
            return ResponseEntity.status(404).body(Map.of("error", "部屋がなくなりました"));
        }
        long now = System.currentTimeMillis();
        String error = room.resetChips(user.getUserId());
        return reply(room, user, error, now);
    }

    // 【Ajax】行動（HIT / STAND / DOUBLE / SURRENDER）
    @PostMapping("/api/room/{id}/action")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> apiAction(@PathVariable String id, @RequestParam String action,
                                                         Principal principal) {
        User user = userService.findByEmail(principal.getName());
        Room room = roomService.get(id);
        if (room == null) {
            return ResponseEntity.status(404).body(Map.of("error", "部屋がなくなりました"));
        }
        Action chosen;
        try {
            chosen = Action.valueOf(action); // "HIT" → Action.HIT
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "不正な操作です"));
        }
        long now = System.currentTimeMillis();
        String error = room.act(user.getUserId(), chosen, now);
        return reply(room, user, error, now);
    }

    // エラーがあれば 400 と理由、なければ新しい状態を返す
    private ResponseEntity<Map<String, Object>> reply(Room room, User user, String error, long now) {
        if (error != null) {
            return ResponseEntity.badRequest().body(Map.of("error", error));
        }
        return ResponseEntity.ok(room.view(user.getUserId(), now));
    }

    // 部屋の一覧を画面用のデータにする
    private List<Map<String, Object>> roomSummaries() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Room room : roomService.list()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", room.getId());
            r.put("name", room.getName());
            r.put("people", room.humanCount());
            r.put("max", Room.SEAT_COUNT);
            r.put("aiLevel", room.getAiLevel().getLabel());
            list.add(r);
        }
        return list;
    }
}
