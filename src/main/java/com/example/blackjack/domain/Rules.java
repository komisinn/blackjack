package com.example.blackjack.domain;

// 勝敗と配当のルールをまとめたクラス
// 1人モード（GameService）と「みんなで遊ぶ」（Room）の両方から使う
// static メソッドなので、new しなくても Rules.judge(...) のように呼べる
public class Rules {

    private Rules() {} // 部品を集めただけのクラスなので new させない

    // 1人分の勝敗を判定する
    public static GameResult judge(Player p, Dealer dealer) {
        Hand ph = p.getHand();
        Hand dh = dealer.getHand();

        if (p.isSurrendered()) return GameResult.SURRENDER;
        if (ph.isBust()) return GameResult.BUST;           // 自分がバストしたらディーラーに関係なく負け
        if (ph.isBlackjack() && dh.isBlackjack()) return GameResult.PUSH;
        if (ph.isBlackjack()) return GameResult.BLACKJACK;
        if (dh.isBlackjack()) return GameResult.LOSE;
        if (dh.isBust()) return GameResult.WIN;
        if (ph.getTotal() > dh.getTotal()) return GameResult.WIN;
        if (ph.getTotal() < dh.getTotal()) return GameResult.LOSE;
        return GameResult.PUSH;
    }

    // 結果からチップの増減を計算する
    public static int calcNet(GameResult result, Player p) {
        int bet = p.getBet();
        int totalBet = p.getTotalBet(); // ダブルなら2倍
        return switch (result) {
            case BLACKJACK -> bet * 3 / 2; // 1.5倍（端数切り捨て）
            case WIN -> totalBet;
            case PUSH -> 0;
            case LOSE, BUST -> -totalBet;
            case SURRENDER -> -(bet / 2);  // 半分だけ失う
        };
    }
}
