package com.example.blackjack.multi;

// 部屋の席1つ分。座っている人の情報を持つ（AIの席や空席の時は Room 側で null にする）
public class Seat {

    private final Long userId;
    private final String userName;
    private int chips;        // 所持チップ（画面に出す用。精算のたびに更新する）
    private Integer bet;      // このゲームの賭け金（まだベットしていなければ null）
    private long lastSeen;    // 最後に画面から状態を取りに来た時刻（ミリ秒）

    public Seat(Long userId, String userName, int chips, long now) {
        this.userId = userId;
        this.userName = userName;
        this.chips = chips;
        this.lastSeen = now;
    }

    public Long getUserId() { return userId; }
    public String getUserName() { return userName; }
    public int getChips() { return chips; }
    public void setChips(int chips) { this.chips = chips; }
    public Integer getBet() { return bet; }
    public void setBet(Integer bet) { this.bet = bet; }
    public long getLastSeen() { return lastSeen; }
    public void setLastSeen(long lastSeen) { this.lastSeen = lastSeen; }
}
