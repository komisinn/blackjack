package com.example.blackjack.multi;

import com.example.blackjack.domain.Player;

// 「みんなで遊ぶ」に参加している人間のプレイヤー
// Player に「どのユーザーか（userId）」を足しただけ
public class HumanPlayer extends Player {

    private final Long userId;

    public HumanPlayer(Long userId, String name) {
        super(name);
        this.userId = userId;
    }

    public Long getUserId() {
        return userId;
    }
}
