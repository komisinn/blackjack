// G15 部屋（みんなで遊ぶ）の動き
//
// 流れ：
//   1. 1秒ごとに GET /multi/api/room/{id}/state で部屋の状態（JSON）をもらって描く（ポーリング）
//      → ほかの人がヒットしても、1秒以内に自分の画面にも出る
//   2. ベット・行動ボタンを押したら POST で送り、返ってきた状態で描き直す
//
// 1人モードの game.js と同じく、カードを配るのも勝敗を決めるのもサーバー側。ここは「もらった状態を描くだけ」。

const base = document.body.dataset.base;   // アプリのURLの先頭（例："/"）
const roomId = document.body.dataset.room; // 部屋番号
const api = base + 'multi/api/room/' + roomId + '/';

// POSTする時に必要なCSRFトークン（<head> の meta タグに入っている）
const csrfToken = document.querySelector('meta[name="_csrf"]').content;
const csrfHeader = document.querySelector('meta[name="_csrf_header"]').content;

const POLL_INTERVAL = 1000; // 状態を取りに行く間隔（ミリ秒）

const actionButtons = document.querySelectorAll('.act');
const errorMsg = document.getElementById('errorMsg');
const betInput = document.getElementById('betAmount'); // 賭け金の入力欄
let sending = false; // 送信中は二重に押せないようにする
let maxBet = 0;      // 賭けられる上限（＝所持チップ。状態をもらうたびに更新）

// ---------- 描画の部品（game.js と同じもの） ----------

// 文字を安全にHTMLへ入れるための変換（< や & をそのまま出さない）
function esc(text) {
    const div = document.createElement('div');
    div.textContent = text;
    return div.innerHTML;
}

function cardHtml(card) {
    if (card.hidden) {
        return '<div class="pc back">?</div>';
    }
    const red = card.red ? 'red' : '';
    return `<div class="pc ${red}"><span class="r">${esc(card.rank)}</span><span class="s">${esc(card.suit)}</span></div>`;
}

function cardKey(card) {
    return card.hidden ? '?' : card.rank + card.suit;
}

function coinHtml(value) {
    return `<span class="num"><span class="coin">c</span>${value.toLocaleString()}</span>`;
}

// 手札を cards に合わせる（増えたカード・めくれたカードだけ書き換える。ほかは動かさない）
function syncCards(box, cards) {
    cards.forEach((card, i) => {
        const old = box.children[i];
        if (!old) {
            box.insertAdjacentHTML('beforeend', cardHtml(card));
            box.lastElementChild.classList.add('deal-in');
        } else if (old.dataset.key !== cardKey(card)) {
            old.outerHTML = cardHtml(card);
            box.children[i].classList.add('deal-in');
        }
        box.children[i].dataset.key = cardKey(card);
    });
    while (box.children.length > cards.length) {
        box.lastElementChild.remove();
    }
}

// 席の入れ物を最初に1回だけ作る
function buildSeats(count) {
    const seatsEl = document.getElementById('seats');
    if (seatsEl.children.length === count) return;
    let html = '';
    for (let i = 0; i < count; i++) {
        html += `<div>
            <span class="namepill" id="seatName${i}"></span>
            <div class="seatchips"><span id="seatChips${i}"></span> <span class="tag" id="seatTag${i}"></span></div>
            <div class="cardbox" id="seatCards${i}"></div>
            <div class="tot" id="seatTotal${i}"></div>
        </div>`;
    }
    seatsEl.innerHTML = html;
}

// ---------- 状態を描く ----------
function render(view) {
    document.getElementById('roomName').textContent = view.name;
    document.getElementById('roomAi').textContent = 'AI：' + view.aiLevel;
    document.getElementById('roomMsg').textContent = view.message;

    // ディーラー
    syncCards(document.getElementById('dealerCards'), view.dealer.cards);
    document.getElementById('dealerLabel').textContent = view.dealer.label;

    // 各席
    buildSeats(view.seats.length);
    view.seats.forEach((seat, i) => {
        const nameEl = document.getElementById('seatName' + i);
        nameEl.textContent = seat.name;
        nameEl.className = 'namepill ' + seat.kind; // you / human / ai / empty で見た目を変える
        document.getElementById('seatChips' + i).innerHTML = seat.kind === 'empty' ? '' : coinHtml(seat.chips);
        const tag = document.getElementById('seatTag' + i);
        tag.textContent = seat.tag;
        tag.className = 'tag ' + seat.tagClass;
        syncCards(document.getElementById('seatCards' + i), seat.cards);
        let total = seat.cards.length > 0 ? String(seat.total) : '';
        if (seat.bet > 0) total += (total ? '　' : '') + 'Bet ' + seat.bet;
        document.getElementById('seatTotal' + i).textContent = total;
    });

    // ベット欄はベットできる時だけ出す（チップが0の時は代わりに「初期額に戻す」を出す）
    document.getElementById('betPanel').hidden = !view.canBet || view.canReset;
    document.getElementById('resetPanel').hidden = !view.canReset;
    maxBet = view.myChips;
    betInput.max = maxBet;
    if (Number(betInput.value) > maxBet) betInput.value = maxBet; // 上限を超えていたら上限に合わせる
    document.getElementById('betMax').textContent = `上限：${maxBet.toLocaleString()}（所持チップまで）`;
    document.getElementById('betLine').textContent =
        `Chips ${view.myChips.toLocaleString()}` + (view.myBet > 0 ? `　／　Bet ${view.myBet.toLocaleString()}` : '');

    // 行動ボタンは自分の番の時だけ押せる
    actionButtons.forEach(btn => {
        const action = btn.dataset.action;
        let enabled = view.myTurn && !sending;
        if (action === 'DOUBLE') enabled = enabled && view.canDouble;
        if (action === 'SURRENDER') enabled = enabled && view.canSurrender;
        btn.disabled = !enabled;
    });
}

// ---------- 通信 ----------

// 状態を取りに行く
async function poll() {
    try {
        const response = await fetch(api + 'state');
        if (response.status === 404) {
            location.href = base + 'multi'; // 部屋がなくなったらロビーへ
            return;
        }
        if (response.ok && !sending) {
            render(await response.json());
        }
    } catch (e) {
        // 通信に失敗しても、次の回でまた試す
    }
    setTimeout(poll, POLL_INTERVAL); // 終わってから次を予約する（通信が遅い時に重ならないように）
}

// POSTで送る（ベット・行動で共通）
async function post(path, body) {
    sending = true;
    errorMsg.textContent = '';
    try {
        const response = await fetch(api + path, {
            method: 'POST',
            headers: { 'Content-Type': 'application/x-www-form-urlencoded', [csrfHeader]: csrfToken },
            body: body
        });
        const data = await response.json();
        if (!response.ok) {
            errorMsg.textContent = data.error || 'エラーが発生しました';
            return;
        }
        sending = false;
        render(data);
    } catch (e) {
        errorMsg.textContent = '通信に失敗しました';
    } finally {
        sending = false;
    }
}

// ---------- ボタン ----------

// 行動ボタン
actionButtons.forEach(btn => {
    btn.addEventListener('click', () => {
        post('action', 'action=' + encodeURIComponent(btn.dataset.action));
    });
});

// 賭け金に足すボタン（+10 など）。所持チップより多くはならない
document.querySelectorAll('[data-add]').forEach(btn => {
    btn.addEventListener('click', () => {
        const next = (Number(betInput.value) || 0) + Number(btn.dataset.add);
        betInput.value = Math.min(next, maxBet);
    });
});

// 全部賭ける ／ 0に戻す
document.getElementById('allInBtn').addEventListener('click', () => { betInput.value = maxBet; });
document.getElementById('clearBtn').addEventListener('click', () => { betInput.value = 0; });

// 手で入力した時も、上限を超えたら上限に直す
betInput.addEventListener('change', () => {
    if (Number(betInput.value) > maxBet) betInput.value = maxBet;
});

// ベットする
document.getElementById('betBtn').addEventListener('click', () => {
    const amount = Math.floor(Number(betInput.value));
    if (!amount || amount < 1) {
        errorMsg.textContent = '賭け金を入れてください';
        return;
    }
    if (amount > maxBet) {
        errorMsg.textContent = '所持チップより多くは賭けられません';
        return;
    }
    post('bet', 'amount=' + amount);
});

// チップを初期額に戻す（チップが0の時だけ出るボタン）
document.getElementById('resetBtn').addEventListener('click', () => {
    post('reset', '');
});

poll(); // 開いたらすぐ1回目
