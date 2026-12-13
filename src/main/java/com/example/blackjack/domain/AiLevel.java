package com.example.blackjack.domain;

// AIプレイヤーの強さ（ベット画面で選ぶ）
public enum AiLevel {
    EASY("よわい", "ルールどおり（17まで引く）"),
    NORMAL("ふつう", "残りのカードからバスト率を計算"),
    HARD("つよい", "1000回シミュレーションして勝率を比べる");

    private final String label;       // 画面に出す名前
    private final String description; // 画面に出す説明

    AiLevel(String label, String description) {
        this.label = label;
        this.description = description;
    }

    public String getLabel() { return label; }
    public String getDescription() { return description; }
}
