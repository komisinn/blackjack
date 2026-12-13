package com.example.blackjack.domain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

// 同じテーブルに座るAIプレイヤー
// 強さ（AiLevel）によって「考え方」が変わる
//   よわい：考えない。ルールどおり 17 になるまで引く
//   ふつう　：残りのカードを数えて「引いたら悪くなる確率」を計算し、50%未満なら引く
//   つよい　：「止まる」「引く」「ダブル」をそれぞれ頭の中で1000回試して、いちばん得なものを選ぶ
//             （モンテカルロ法。将棋や囲碁のAIでも使われる考え方）
// 考えた内容は thought に入れて、画面のAIの席に表示する
//
// ★ズルはしない：AIが見てよいのは「自分の手札」「ディーラーの表のカード」
//   「まだ出ていないカードが何枚ずつあるか」だけ。
//   山札の並び順や、ディーラーの伏せ札の中身は見ない（伏せ札は「まだ出ていないカード」の1枚として扱う）
public class AiPlayer extends Player {

    public static final int AI_BET = 25;        // AIは毎回25チップ賭ける
    public static final int STAND_LIMIT = 17;   // よわい：この点数以上になったら引くのをやめる
    public static final int SIMULATIONS = 1000; // つよい：1つの行動につき何回試すか

    private int chips;                      // AIの所持チップ（画面に表示するだけで、DBには保存しない）
    private final AiLevel level;            // AIの強さ
    private String thought = "";            // 最後に考えた内容（画面に表示する）
    private final Random random = new Random();

    public AiPlayer(String name, int chips, AiLevel level) {
        super(name);
        this.chips = chips;
        this.level = level;
        setBet(AI_BET);
    }

    // 自分の番を最後まで自動でプレイする
    public void playTurn(Deck deck, Dealer dealer) {
        int up = dealer.getUpCard().getValue(); // ディーラーの表のカード（2〜11。A は 11）
        while (!isDone()) {
            List<Integer> unknown = unknownCards(deck, dealer); // 1枚引くたびに数え直す
            Action action = decide(up, unknown);
            switch (action) {
                case DOUBLE -> doubleDown(deck.draw()); // 1枚だけ引いて番が終わる
                case HIT -> hit(deck.draw());           // バストか21になると hit() の中で番が終わる
                default -> stand();
            }
        }
    }

    // AIから見えていないカードの点数一覧 ＝ 山札の残り ＋ ディーラーの伏せ札
    // 並び順は使わず「どの点数が何枚あるか」だけを使う
    private List<Integer> unknownCards(Deck deck, Dealer dealer) {
        List<Integer> values = new ArrayList<>();
        for (Card c : deck.getRemainingCards()) {
            values.add(c.getValue());
        }
        values.add(dealer.getHand().getCards().get(1).getValue()); // 伏せ札（中身はわからない1枚として混ぜる）
        return values;
    }

    // 次の行動を決める（レベルごとに考え方を変える）
    private Action decide(int up, List<Integer> unknown) {
        return switch (level) {
            case EASY -> decideEasy();
            case NORMAL -> decideNormal(unknown);
            case HARD -> decideHard(up, unknown);
        };
    }

    // ---------------------------------------------------------
    // よわい：考えずにルールどおり
    // ---------------------------------------------------------
    private Action decideEasy() {
        int total = hand.getTotal();
        Action action = total < STAND_LIMIT ? Action.HIT : Action.STAND;
        thought = total + "：ルールどおり → " + action.name();
        return action;
    }

    // ---------------------------------------------------------
    // ふつう：「もう1枚引いたら悪くなる確率」を計算する
    //   悪くなる ＝ バストする、または合計が今より下がる（Aを1に戻す時など）
    //   例：合計15で、残りに7〜K が多ければバストしやすい → 止まる
    // ---------------------------------------------------------
    private Action decideNormal(List<Integer> unknown) {
        int total = hand.getTotal();
        int worse = 0; // 悪くなるカードの枚数
        for (int value : unknown) {
            SimHand after = SimHand.of(hand);
            after.add(value);
            if (after.total() > 21 || after.total() <= total) {
                worse++;
            }
        }
        int rate = worse * 100 / unknown.size(); // 悪くなる確率（%）
        Action action = rate < 50 ? Action.HIT : Action.STAND;
        thought = total + "：悪くなる確率 " + rate + "% → " + action.name();
        return action;
    }

    // ---------------------------------------------------------
    // つよい：シミュレーションで勝率を比べる
    // ---------------------------------------------------------
    private Action decideHard(int up, List<Integer> unknown) {
        int total = hand.getTotal();

        // それぞれの行動を1000回ずつ試して「平均でどれだけ得するか（期待値）」を出す
        double stand = simulate(up, unknown, Action.STAND);
        double hit = simulate(up, unknown, Action.HIT);
        boolean canDouble = hand.size() == 2 && chips >= getBet() * 2;
        double dbl = canDouble ? simulate(up, unknown, Action.DOUBLE) : -99;

        // いちばん得するものを選ぶ
        Action action = Action.STAND;
        double best = stand;
        if (hit > best) { action = Action.HIT; best = hit; }
        if (dbl > best) { action = Action.DOUBLE; }

        thought = total + "：止まる " + toRate(stand) + "% / 引く " + toRate(hit) + "% → " + action.name();
        return action;
    }

    // 期待値（-1〜+1）を「勝率っぽい％」に直す（引き分けは半分勝ちとして数える）
    private int toRate(double ev) {
        return (int) Math.round((ev + 1) / 2 * 100);
    }

    // 1つの行動を SIMULATIONS 回試して、平均の得点を返す（勝ち +1 ／ 引き分け 0 ／ 負け -1）
    //   STAND  … 今のまま止まる
    //   HIT    … 1枚引き、そのあとは 17 になるまで引く（ソフトの時は 18 まで）
    //   DOUBLE … 1枚だけ引いて止まる。賭け金が2倍なので得点も2倍
    private double simulate(int up, List<Integer> unknown, Action action) {
        List<Integer> pool = new ArrayList<>(unknown);
        int score = 0;
        int count = 0;
        for (int i = 0; i < SIMULATIONS; i++) {
            Collections.shuffle(pool, random); // 「もしこの順番で出てきたら」を想像する
            int next = 0;

            // ディーラーの伏せ札を想像する
            SimHand dealer = new SimHand();
            dealer.add(up);
            dealer.add(pool.get(next++));
            if (dealer.total() == 21) {
                continue; // ディーラーがブラックジャックならゲームはもう終わっているはずなので、この想像は使わない
            }

            // 自分の行動
            SimHand me = SimHand.of(hand);
            if (action == Action.HIT) {
                me.add(pool.get(next++));
                while (me.total() < 17 || (me.isSoft() && me.total() < 18)) {
                    me.add(pool.get(next++));
                }
            } else if (action == Action.DOUBLE) {
                me.add(pool.get(next++));
            }

            // 勝ち負けを判定
            int result;
            if (me.total() > 21) {
                result = -1; // バストしたらディーラーに関係なく負け
            } else {
                while (dealer.total() < Dealer.STAND_LIMIT) { // ディーラーは17まで引く
                    dealer.add(pool.get(next++));
                }
                if (dealer.total() > 21 || me.total() > dealer.total()) result = 1;
                else if (me.total() < dealer.total()) result = -1;
                else result = 0;
            }
            score += (action == Action.DOUBLE) ? result * 2 : result;
            count++;
        }
        return count == 0 ? 0 : (double) score / count;
    }

    // シミュレーション用の軽い手札（点数だけ持つ）
    private static class SimHand {
        private int sum;  // 合計
        private int aces; // 11として数えているAの枚数

        static SimHand of(Hand hand) {
            SimHand h = new SimHand();
            for (Card c : hand.getCards()) {
                h.add(c.getValue());
            }
            return h;
        }

        void add(int value) {
            sum += value;
            if (value == 11) aces++;
            while (sum > 21 && aces > 0) { // 21を超えたら A を 11 → 1 に直す
                sum -= 10;
                aces--;
            }
        }

        int total() { return sum; }
        boolean isSoft() { return aces > 0; }
    }

    @Override
    public boolean isAi() {
        return true;
    }

    public int getChips() { return chips; }
    public void setChips(int chips) { this.chips = chips; }
    public AiLevel getLevel() { return level; }
    public String getThought() { return thought; }
}
