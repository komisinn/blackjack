package com.example.blackjack.multi;

import com.example.blackjack.domain.Dealer;
import com.example.blackjack.domain.Player;

// 部屋（Room）からチップを動かす時の窓口
// Room は「ゲームの進め方」だけを担当し、DBの読み書きはこのインターフェースの向こう側（RoomService）に任せる
// こうしておくと、Room だけを取り出してテストしやすい
public interface ChipBank {

    // 賭け金を払う（足りなければ false）
    boolean pay(Long userId, int amount);

    // チップを戻す
    void refund(Long userId, int amount);

    // 決着後の精算をして、精算後の所持チップを返す（gamesテーブルにも保存する）
    int settle(Long userId, Player player, Dealer dealer);

    // チップが0の時に初期額へ戻して、戻した後の所持チップを返す（0でなければ IllegalArgumentException）
    int resetChips(Long userId);
}
