package com.example.blackjack.multi;

import com.example.blackjack.domain.AiLevel;
import com.example.blackjack.domain.Dealer;
import com.example.blackjack.domain.Player;
import com.example.blackjack.service.GameService;
import com.example.blackjack.service.UserService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

// 「みんなで遊ぶ」の部屋をまとめて管理するクラス
//
// ・部屋はDBではなくメモリ（Map）に置く。アプリを再起動すると部屋は消える（チップと戦績はDBに残る）
// ・1人が入れる部屋は1つだけ。別の部屋に入ったら、前の部屋からは出る
// ・誰もいなくなった部屋は消す
@Service
public class RoomService implements ChipBank {

    // 部屋番号 → 部屋（ConcurrentHashMap：複数の人が同時に使っても壊れないMap）
    private final Map<String, Room> rooms = new ConcurrentHashMap<>();
    // ユーザーID → 今いる部屋の番号
    private final Map<Long, String> userRoom = new ConcurrentHashMap<>();

    private final GameService gameService;
    private final UserService userService;
    private final Random random = new Random();

    public RoomService(GameService gameService, UserService userService) {
        this.gameService = gameService;
        this.userService = userService;
    }

    // 部屋を作って、作った人がそのまま座る
    public Room create(String name, AiLevel aiLevel, Long userId, String userName, int chips) {
        String id;
        do {
            id = String.format("%04d", random.nextInt(10000)); // 0000〜9999 のランダムな4桁
        } while (rooms.containsKey(id));

        String roomName = (name == null || name.isBlank()) ? userName + "の部屋" : name.trim();
        if (roomName.length() > 20) {
            roomName = roomName.substring(0, 20);
        }
        Room room = new Room(id, roomName, aiLevel, this, now());
        rooms.put(id, room);
        join(id, userId, userName, chips);
        return room;
    }

    // 部屋に入る。うまくいけば null、ダメなら理由を返す
    public String join(String roomId, Long userId, String userName, int chips) {
        Room room = rooms.get(roomId);
        if (room == null) {
            return "部屋番号 " + roomId + " の部屋は見つかりませんでした";
        }
        String current = userRoom.get(userId);
        if (current != null && !current.equals(roomId)) {
            leave(userId); // 別の部屋にいたら、そっちは出る
        }
        if (!room.join(userId, userName, chips, now())) {
            return "この部屋は満席です";
        }
        userRoom.put(userId, roomId);
        return null;
    }

    // 部屋を出る
    public void leave(Long userId) {
        String roomId = userRoom.remove(userId);
        if (roomId == null) {
            return;
        }
        Room room = rooms.get(roomId);
        if (room != null) {
            room.leave(userId, now());
            removeIfEmpty(room);
        }
    }

    // 部屋を取り出す（時間も進めておく）。なければ null
    public Room get(String roomId) {
        Room room = rooms.get(roomId);
        if (room != null) {
            room.tick(now());
            if (removeIfEmpty(room)) {
                return null;
            }
        }
        return room;
    }

    // 部屋の一覧（ロビー画面用）
    public List<Room> list() {
        List<Room> result = new ArrayList<>();
        for (Room room : rooms.values()) {
            room.tick(now()); // 連絡の途切れた人を外す
            if (!removeIfEmpty(room)) {
                result.add(room);
            }
        }
        result.sort((a, b) -> a.getId().compareTo(b.getId()));
        return result;
    }

    // そのユーザーが今いる部屋の番号（いなければ null）
    public String roomOf(Long userId) {
        return userRoom.get(userId);
    }

    // 誰もいなくなった部屋を消す
    private boolean removeIfEmpty(Room room) {
        if (room.humanCount() == 0) {
            rooms.remove(room.getId());
            userRoom.values().removeIf(id -> id.equals(room.getId()));
            return true;
        }
        return false;
    }

    private long now() {
        return System.currentTimeMillis();
    }

    // ---------- ChipBank：チップの出し入れは GameService（DB）に任せる ----------
    @Override
    public boolean pay(Long userId, int amount) {
        return gameService.payChips(userId, amount);
    }

    @Override
    public void refund(Long userId, int amount) {
        gameService.refundChips(userId, amount);
    }

    @Override
    public int settle(Long userId, Player player, Dealer dealer) {
        return gameService.settleById(userId, player, dealer).chipsAfter();
    }

    @Override
    public int resetChips(Long userId) {
        userService.resetChips(userId); // ホームの「初期額に戻す」と同じ処理（0の時だけ1,000に戻す）
        return userService.findById(userId).getChips();
    }
}
