package com.example.blackjack.multi;

import com.example.blackjack.domain.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 「みんなで遊ぶ」の部屋1つ分（テーブル1つ）
//
// 1ゲームの流れ：
//   BETTING（ベット 15秒）→ PLAYING（席の順番に行動。1人30秒）→ RESULT（結果 6秒）→ また BETTING へ
//
// ・席は4つ。人が座っていない席にはAIが座る
// ・ベットしなかった人は、そのゲームはお休み
// ・時間切れの判定は tick() で行う。画面が1秒ごとに状態を取りに来るので、そのたびに tick() が呼ばれる
//
// ★複数の人が同時にボタンを押しても状態が壊れないように、外から呼ぶメソッドには synchronized を付けている
//   （synchronized：同じ部屋の処理は1つずつ順番に実行される）
public class Room {

    public static final int SEAT_COUNT = 4;       // 席の数
    public static final int BET_SECONDS = 15;     // ベットの制限時間
    public static final int TURN_SECONDS = 30;    // 1人の持ち時間（過ぎたら自動でスタンド）
    public static final int RESULT_SECONDS = 6;   // 結果を見せる時間
    public static final int TIMEOUT_SECONDS = 20; // この間 画面から連絡がなければ、部屋を出たことにする
    public static final int DECKS = 6;            // 使うトランプの組数
    public static final int AI_INITIAL_CHIPS = 1000; // AIの初期チップ（1人モードと同じ）

    public enum Phase { BETTING, PLAYING, RESULT }

    private final String id;        // 部屋番号（4桁）
    private final String name;      // 部屋の名前
    private final AiLevel aiLevel;  // 空いた席に座るAIの強さ
    private final ChipBank bank;    // チップの支払い・精算の窓口

    private final Seat[] seats = new Seat[SEAT_COUNT];         // 座っている人（null なら空席）
    private final Player[] hands = new Player[SEAT_COUNT];     // このゲームの手札（null ならお休み）
    private final int[] aiChips = new int[SEAT_COUNT];         // 席ごとのAIのチップ

    private Phase phase = Phase.BETTING;
    private long deadline;  // 今の段階の締め切り時刻（ミリ秒）
    private Deck deck;
    private Dealer dealer;
    private int turn = -1;  // 今行動している席の番号（いなければ -1）

    public Room(String id, String name, AiLevel aiLevel, ChipBank bank, long now) {
        this.id = id;
        this.name = name;
        this.aiLevel = aiLevel;
        this.bank = bank;
        for (int i = 0; i < SEAT_COUNT; i++) {
            aiChips[i] = AI_INITIAL_CHIPS;
        }
        this.deadline = now + BET_SECONDS * 1000L;
    }

    // =========================================================
    // 入る・出る
    // =========================================================

    // 席に座る。満席なら false
    public synchronized boolean join(Long userId, String userName, int chips, long now) {
        if (seatOf(userId) >= 0) {
            return true; // もう座っている
        }
        for (int i = 0; i < SEAT_COUNT; i++) {
            if (seats[i] == null) {
                boolean firstPerson = humanCount() == 0;
                seats[i] = new Seat(userId, userName, chips, now);
                if (firstPerson && phase == Phase.BETTING) {
                    deadline = now + BET_SECONDS * 1000L; // 最初の1人が来た時からベットの時間を数える
                }
                return true;
            }
        }
        return false;
    }

    // 部屋を出る
    public synchronized void leave(Long userId, long now) {
        int i = seatOf(userId);
        if (i < 0) {
            return;
        }
        Seat seat = seats[i];
        seats[i] = null;

        // ベットしたまま、配られる前に出た → 賭け金を返す
        if (phase == Phase.BETTING && seat.getBet() != null) {
            bank.refund(userId, seat.getBet());
        }
        // プレイ中に出た → その人の手札はスタンド扱い（賭け金はそのまま勝負する）
        if (phase == Phase.PLAYING && hands[i] instanceof HumanPlayer hp && !hp.isDone()) {
            hp.stand();
            if (turn == i) {
                nextTurn(now);
            }
        }
    }

    // 画面から状態を取りに来たことを記録する（来なくなったら部屋を出たことにするため）
    public synchronized void touch(Long userId, long now) {
        int i = seatOf(userId);
        if (i >= 0) {
            seats[i].setLastSeen(now);
        }
    }

    // =========================================================
    // ベット・行動
    // =========================================================

    // ベットする。うまくいけば null、ダメなら理由を返す
    public synchronized String bet(Long userId, int amount, long now) {
        int i = seatOf(userId);
        if (i < 0) return "この部屋に座っていません";
        if (phase != Phase.BETTING) return "今はベットできません";
        Seat seat = seats[i];
        if (seat.getBet() != null) return "もうベットしています";
        if (amount < 1) return "賭け金を決めてください";
        if (!bank.pay(userId, amount)) return "チップが足りません";

        seat.setBet(amount);
        seat.setChips(seat.getChips() - amount);

        // 座っている全員がベットしたら、時間を待たずに配る
        if (allHumansBet()) {
            startRound(now);
        }
        return null;
    }

    // チップが0になった人が、部屋の中で初期額（1,000）に戻す。うまくいけば null、ダメなら理由を返す
    //   ・ゲームの途中で増えると困るので、ベットの時間だけ
    //   ・ホームの「初期額に戻す」と同じく、チップが0の時だけ
    public synchronized String resetChips(Long userId) {
        int i = seatOf(userId);
        if (i < 0) return "この部屋に座っていません";
        if (phase != Phase.BETTING) return "ベットの時間だけ戻せます";
        Seat seat = seats[i];
        if (seat.getBet() != null) return "もうベットしています";
        if (seat.getChips() > 0) return "チップが残っている間は戻せません";
        try {
            seat.setChips(bank.resetChips(userId)); // DBのチップを戻して、席のチップも同じ数にする
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        return null;
    }

    // 行動する（HIT / STAND / DOUBLE / SURRENDER）。うまくいけば null、ダメなら理由を返す
    public synchronized String act(Long userId, Action action, long now) {
        int i = seatOf(userId);
        if (phase != Phase.PLAYING || i < 0 || turn != i || !(hands[i] instanceof HumanPlayer p)) {
            return "今はあなたの番ではありません";
        }
        switch (action) {
            case HIT -> p.hit(deck.draw());
            case STAND -> p.stand();
            case DOUBLE -> {
                if (p.getHand().size() != 2) return "ダブルは最初の2枚の時だけできます";
                if (!bank.pay(userId, p.getBet())) return "チップが足りません";
                seats[i].setChips(seats[i].getChips() - p.getBet());
                p.doubleDown(deck.draw());
            }
            case SURRENDER -> {
                if (p.getHand().size() != 2) return "サレンダーは最初の2枚の時だけできます";
                p.surrender();
            }
        }
        if (p.isDone()) {
            nextTurn(now);
        } else {
            deadline = now + TURN_SECONDS * 1000L; // ヒットしたら持ち時間をリセット
        }
        return null;
    }

    // =========================================================
    // 時間の管理（画面から状態を取りに来るたびに呼ばれる）
    // =========================================================
    public synchronized void tick(long now) {
        // 連絡が途切れた人は部屋を出たことにする（ブラウザを閉じた時など）
        for (int i = 0; i < SEAT_COUNT; i++) {
            if (seats[i] != null && now - seats[i].getLastSeen() > TIMEOUT_SECONDS * 1000L) {
                leave(seats[i].getUserId(), now);
            }
        }

        if (now < deadline) {
            return; // まだ締め切り前
        }
        switch (phase) {
            case BETTING -> {
                if (anyoneBet()) {
                    startRound(now);   // 誰か1人でもベットしていれば配る
                } else {
                    deadline = now + BET_SECONDS * 1000L; // 誰もベットしていなければ待ち続ける
                }
            }
            case PLAYING -> {
                if (turn >= 0 && hands[turn] != null) {
                    hands[turn].stand(); // 持ち時間切れ → 自動でスタンド
                }
                nextTurn(now);
            }
            case RESULT -> resetForNextGame(now);
        }
    }

    // =========================================================
    // ゲームの進行（中だけで使う）
    // =========================================================

    // カードを配ってゲームを始める
    private void startRound(long now) {
        deck = new Deck(DECKS);
        dealer = new Dealer();
        for (int i = 0; i < SEAT_COUNT; i++) {
            Seat seat = seats[i];
            if (seat == null) {
                // 空席 → AIが座る（チップが賭け金より少なくなっていたら初期額に戻す）
                if (aiChips[i] < AiPlayer.AI_BET) {
                    aiChips[i] = AI_INITIAL_CHIPS;
                }
                hands[i] = new AiPlayer("AI" + (i + 1), aiChips[i], aiLevel);
            } else if (seat.getBet() != null) {
                HumanPlayer p = new HumanPlayer(seat.getUserId(), seat.getUserName());
                p.setBet(seat.getBet());
                hands[i] = p;
            } else {
                hands[i] = null; // 座っているけどベットしなかった人はお休み
            }
        }

        // 1人1枚ずつ、それを2周（ディーラーは各周の最後）
        for (int round = 0; round < 2; round++) {
            for (Player p : hands) {
                if (p != null) {
                    p.receive(deck.draw());
                }
            }
            dealer.receive(deck.draw());
        }

        phase = Phase.PLAYING;
        turn = -1;
        if (dealer.getHand().isBlackjack()) {
            finishRound(now); // ディーラーがブラックジャックなら、誰も行動せずに決着
        } else {
            nextTurn(now);
        }
    }

    // 次の人に番を回す。AIはその場で行動し、人間の番になったら止まって待つ
    private void nextTurn(long now) {
        while (++turn < SEAT_COUNT) {
            Player p = hands[turn];
            if (p == null || p.isDone()) {
                continue;
            }
            if (p instanceof AiPlayer ai) {
                ai.playTurn(deck, dealer);
                continue;
            }
            if (p.getHand().isBlackjack()) {
                p.setDone(true); // ブラックジャックなら行動不要
                continue;
            }
            deadline = now + TURN_SECONDS * 1000L; // この人の持ち時間スタート
            return;
        }
        finishRound(now); // 全員終わったら決着
    }

    // ディーラーが引いて、全員の勝ち負けを決めて、チップを精算する
    private void finishRound(long now) {
        turn = -1;
        if (!dealer.getHand().isBlackjack()) {
            dealer.playTurn(deck);
        }
        for (int i = 0; i < SEAT_COUNT; i++) {
            Player p = hands[i];
            if (p == null) {
                continue;
            }
            p.setResult(Rules.judge(p, dealer));
            if (p instanceof AiPlayer ai) {
                aiChips[i] = Math.max(0, ai.getChips() + Rules.calcNet(ai.getResult(), ai));
                ai.setChips(aiChips[i]);
            } else if (p instanceof HumanPlayer hp) {
                int chipsAfter = bank.settle(hp.getUserId(), hp, dealer); // DBに保存（途中で出た人も精算する）
                if (seats[i] != null && seats[i].getUserId().equals(hp.getUserId())) {
                    seats[i].setChips(chipsAfter);
                }
            }
        }
        phase = Phase.RESULT;
        deadline = now + RESULT_SECONDS * 1000L;
    }

    // 次のゲームの準備
    private void resetForNextGame(long now) {
        for (int i = 0; i < SEAT_COUNT; i++) {
            hands[i] = null;
            if (seats[i] != null) {
                seats[i].setBet(null);
            }
        }
        dealer = null;
        phase = Phase.BETTING;
        deadline = now + BET_SECONDS * 1000L;
    }

    // =========================================================
    // 画面に渡すデータ（viewerId の人から見た状態）
    // =========================================================
    public synchronized Map<String, Object> view(Long viewerId, long now) {
        int me = seatOf(viewerId);
        int secondsLeft = (int) Math.max(0, (deadline - now + 999) / 1000);

        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", id);
        v.put("name", name);
        v.put("aiLevel", aiLevel.getLabel());
        v.put("phase", phase.name());
        v.put("seated", me >= 0);
        v.put("secondsLeft", secondsLeft);

        // --- ディーラー ---
        Map<String, Object> d = new LinkedHashMap<>();
        List<Map<String, Object>> dealerCards = new ArrayList<>();
        String dealerLabel = "";
        if (dealer != null) {
            List<Card> dc = dealer.getHand().getCards();
            for (int i = 0; i < dc.size(); i++) {
                boolean hidden = phase == Phase.PLAYING && i == 1; // プレイ中は2枚目を伏せる（中身は送らない）
                dealerCards.add(cardView(dc.get(i), hidden));
            }
            dealerLabel = phase == Phase.PLAYING
                    ? "アップカード " + rankLabel(dealer.getUpCard())
                    : "合計 " + dealer.getHand().getTotal();
        }
        d.put("cards", dealerCards);
        d.put("label", dealerLabel);
        v.put("dealer", d);

        // --- 各席 ---
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < SEAT_COUNT; i++) {
            list.add(seatView(i, me));
        }
        v.put("seats", list);

        // --- 自分ができること ---
        Seat mySeat = me >= 0 ? seats[me] : null;
        Player myHand = me >= 0 ? hands[me] : null;
        boolean myTurn = phase == Phase.PLAYING && me >= 0 && turn == me;
        v.put("myChips", mySeat != null ? mySeat.getChips() : 0);
        v.put("myBet", mySeat != null && mySeat.getBet() != null ? mySeat.getBet() : 0);
        v.put("canBet", phase == Phase.BETTING && mySeat != null && mySeat.getBet() == null);
        // チップが0の時は、ベットの代わりに「初期額に戻す」ボタンを出す
        v.put("canReset", phase == Phase.BETTING && mySeat != null && mySeat.getBet() == null
                && mySeat.getChips() <= 0);
        v.put("myTurn", myTurn);
        v.put("canDouble", myTurn && myHand.getHand().size() == 2 && mySeat.getChips() >= myHand.getBet());
        v.put("canSurrender", myTurn && myHand.getHand().size() == 2);
        v.put("message", message(me, secondsLeft));
        return v;
    }

    // 画面の上に出すメッセージ
    private String message(int me, int secondsLeft) {
        switch (phase) {
            case BETTING:
                if (humanCount() == 0) return "参加者を待っています";
                if (me >= 0 && seats[me].getBet() != null) return "ほかの人のベットを待っています（あと" + secondsLeft + "秒）";
                return "ベットしてください（あと" + secondsLeft + "秒）";
            case PLAYING:
                if (me >= 0 && hands[me] instanceof AiPlayer) return "次のゲームから参加します";
                if (turn == me) return "あなたの番です（あと" + secondsLeft + "秒）";
                if (turn >= 0 && hands[turn] != null) return hands[turn].getName() + " の番です（あと" + secondsLeft + "秒）";
                return "";
            default:
                if (me >= 0 && hands[me] != null && hands[me].getResult() != null) {
                    return "結果：" + hands[me].getResult().getLabel() + "　まもなく次のゲーム";
                }
                return "結果発表　まもなく次のゲーム";
        }
    }

    // 席1つ分の表示データ
    private Map<String, Object> seatView(int i, int me) {
        Map<String, Object> s = new LinkedHashMap<>();
        Seat seat = seats[i];
        Player p = hands[i];

        // 席の種類：you（自分）／human（ほかの人）／ai／empty（空席）
        String kind;
        String name;
        String note = ""; // 席の下に出す小さい文字
        if (seat != null && p instanceof AiPlayer) {
            // ゲームの途中で座った人：このゲームはAIが続きをプレイし、次のゲームから参加する
            kind = "ai";
            name = p.getName();
            note = "次のゲームから " + seat.getUserName();
        } else if (seat != null) {
            kind = (i == me) ? "you" : "human";
            name = seat.getUserName();
        } else if (p instanceof HumanPlayer) {
            kind = "human";
            name = p.getName() + "（退出）"; // ゲームの途中で出た人
        } else if (p instanceof AiPlayer) {
            kind = "ai";
            name = p.getName();
        } else {
            kind = "empty";
            name = "空席";
        }
        s.put("kind", kind);
        s.put("name", name);
        s.put("chips", (p instanceof AiPlayer ai) ? ai.getChips() : (seat != null ? seat.getChips() : aiChips[i]));

        // 手札
        List<Map<String, Object>> cards = new ArrayList<>();
        if (p != null) {
            for (Card c : p.getHand().getCards()) {
                cards.add(cardView(c, false));
            }
        }
        s.put("cards", cards);
        s.put("total", p != null ? p.getHand().getTotal() : 0);
        s.put("bet", p != null ? p.getTotalBet() : (seat != null && seat.getBet() != null ? seat.getBet() : 0));
        s.put("think", !note.isEmpty() ? note
                : (p instanceof AiPlayer ai && phase != Phase.BETTING ? ai.getThought() : ""));

        // 席の横に出すタグ
        String tag;
        String tagClass;
        if (phase == Phase.BETTING) {
            if (seat == null) { tag = "AIが座ります"; tagClass = "wait"; }
            else if (seat.getBet() != null) { tag = "ベット済み"; tagClass = "STAND"; }
            else { tag = "ベット中"; tagClass = "turn"; }
        } else if (p == null) {
            tag = "お休み"; tagClass = "wait";
        } else if (phase == Phase.RESULT && p.getResult() != null) {
            tag = p.getResult().getTag(); tagClass = tag;
        } else if (turn == i) {
            tag = (i == me) ? "あなたの番" : "行動中"; tagClass = "turn";
        } else if (p.isDone()) {
            tag = p.getHand().isBust() ? "BUST" : p.isDoubled() ? "DOUBLE" : p.isSurrendered() ? "SUR" : "STAND";
            tagClass = tag;
        } else {
            tag = "待機中"; tagClass = "wait";
        }
        s.put("tag", tag);
        s.put("tagClass", tagClass);
        return s;
    }

    private Map<String, Object> cardView(Card card, boolean hidden) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("hidden", hidden);
        if (!hidden) {
            c.put("rank", card.getRank());
            c.put("suit", card.getSuit());
            c.put("red", card.isRed());
        }
        return c;
    }

    private String rankLabel(Card card) {
        return card.getRank();
    }

    // =========================================================
    // 小道具
    // =========================================================

    // そのユーザーが座っている席の番号（いなければ -1）
    private int seatOf(Long userId) {
        for (int i = 0; i < SEAT_COUNT; i++) {
            if (seats[i] != null && seats[i].getUserId().equals(userId)) {
                return i;
            }
        }
        return -1;
    }

    // 座っている人の数
    public synchronized int humanCount() {
        int count = 0;
        for (Seat s : seats) {
            if (s != null) count++;
        }
        return count;
    }

    private boolean allHumansBet() {
        for (Seat s : seats) {
            if (s != null && s.getBet() == null) return false;
        }
        return humanCount() > 0;
    }

    private boolean anyoneBet() {
        for (Seat s : seats) {
            if (s != null && s.getBet() != null) return true;
        }
        return false;
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public AiLevel getAiLevel() { return aiLevel; }
    public synchronized Phase getPhase() { return phase; }
}
