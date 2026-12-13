// G15 部屋（みんなで遊ぶ）の動き
//
// 流れ：
//   1. 1秒ごとに GET /multi/api/room/{id}/state で部屋の状態（JSON）をもらって描く（ポーリング）
//      → ほかの人がヒットしても、1秒以内に自分の画面にも出る
//   2. ベット・行動ボタンを押したら POST で送り、返ってきた状態で描き直す
//   3. 1人で遊ぶ（game.js）と同じく、カードは1枚ずつ出し、ディーラーの裏のカードは最後にめくる
//
// カードを配るのも勝敗を決めるのもサーバー側。ここは「もらった状態を描くだけ」。

const base = document.body.dataset.base;   // アプリのURLの先頭（例："/"）
const roomId = document.body.dataset.room; // 部屋番号
const api = base + 'multi/api/room/' + roomId + '/';

// POSTする時に必要なCSRFトークン（<head> の meta タグに入っている）
const csrfToken = document.querySelector('meta[name="_csrf"]').content;
const csrfHeader = document.querySelector('meta[name="_csrf_header"]').content;

const POLL_INTERVAL = 1000; // 状態を取りに行く間隔（ミリ秒）
const CARD_DELAY = 450;     // カードを1枚出すごとに待つ時間（みんなで遊ぶは持ち時間があるので1人用より少し速め）

const actionButtons = document.querySelectorAll('.act');
const errorMsg = document.getElementById('errorMsg');
let sending = false;    // 送信中は二重に押せないようにする
let maxBet = 0;         // 賭けられる上限（＝所持チップ。状態をもらうたびに更新）

// 演出用
let shown = null;       // 今画面に出しているカードの枚数 { seats: [...], dealer: n, dealerHidden: true/false }
let lastView = null;    // 最後に全部描いた状態（演出中に、前のチップやタグを出すのに使う）
let animating = false;  // 演出の最中は true
let pending = null;     // 演出の最中に届いた新しい状態（演出が終わってから描く）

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
    const betPanel = document.getElementById('betPanel');
    const showBet = view.canBet && !view.canReset;
    if (showBet && betPanel.hidden) {
        stack = []; // 新しくベット欄が出たら、置いたチップを空にする
    }
    betPanel.hidden = !showBet;
    document.getElementById('resetPanel').hidden = !view.canReset;
    maxBet = view.myChips;
    renderBet();
    document.getElementById('betLine').textContent =
        `Chips ${view.myChips.toLocaleString()}` + (view.myBet > 0 ? `　／　Bet ${view.myBet.toLocaleString()}` : '');

    // 行動ボタンは自分の番の時だけ押せる（演出の最中は押せない）
    actionButtons.forEach(btn => {
        const action = btn.dataset.action;
        let enabled = view.myTurn && !sending && !animating;
        if (action === 'DOUBLE') enabled = enabled && view.canDouble;
        if (action === 'SURRENDER') enabled = enabled && view.canSurrender;
        btn.disabled = !enabled;
    });
}

// ---------- カードを1枚ずつ出す演出（game.js と同じ考え方） ----------

function wait(ms) {
    return new Promise(resolve => setTimeout(resolve, ms));
}

// 見えているカードだけで合計を計算する（A は 11、21を超えたら 1 に直す）
function calcTotal(cards) {
    let total = 0;
    let aces = 0;
    for (const c of cards) {
        if (c.hidden) continue;
        if (c.rank === 'A') { total += 11; aces++; }
        else if (['J', 'Q', 'K'].includes(c.rank)) total += 10;
        else total += Number(c.rank);
    }
    while (total > 21 && aces > 0) { total -= 10; aces--; }
    return total;
}

// 「カードを count 枚まで見せた状態」の view を作る
//   hideHole：ディーラーの2枚目をまだ裏向きにしておく
//   決着（RESULT）の演出中は、勝ち負け・チップ・メッセージを前のままにしておく（先に結果が分からないように）
function partialView(view, count, hideHole) {
    const v = structuredClone(view);
    const masking = view.phase === 'RESULT';
    v.seats.forEach((seat, i) => {
        seat.cards = seat.cards.slice(0, count.seats[i]);
        seat.total = calcTotal(seat.cards);
        if (masking) {
            const before = lastView && lastView.seats[i];
            seat.tag = before ? before.tag : '';
            seat.tagClass = before ? before.tagClass : '';
            if (before) seat.chips = before.chips;
        }
    });
    v.dealer.cards = v.dealer.cards.slice(0, count.dealer);
    if (hideHole && v.dealer.cards.length >= 2) {
        v.dealer.cards[1] = { hidden: true };
    }
    if (masking) {
        v.dealer.label = '合計 ' + calcTotal(v.dealer.cards);
        v.message = 'ディーラーの番です';
        if (lastView) {
            v.myChips = lastView.myChips;
            v.myBet = lastView.myBet;
        }
    }
    v.canBet = false;
    v.canReset = false;
    return v;
}

// 前の状態（shown）から新しい状態（view）まで、カードを1枚ずつ出していく
async function animateTo(view) {
    animating = true;
    const target = { seats: view.seats.map(s => s.cards.length), dealer: view.dealer.cards.length };
    const count = structuredClone(shown);
    // 決着した時は、ディーラーの裏のカードを最後までめくらないでおく
    let hideHole = view.phase === 'RESULT' && shown.dealerHidden;

    async function step() {
        render(partialView(view, count, hideHole));
        await wait(CARD_DELAY);
    }

    // 配り始め：本物のカジノと同じく、全員に1枚ずつ2周配る
    if (count.dealer === 0 && target.dealer > 0) {
        for (let round = 1; round <= 2; round++) {
            for (let i = 0; i < count.seats.length; i++) {
                if (count.seats[i] < Math.min(round, target.seats[i])) { count.seats[i]++; await step(); }
            }
            if (count.dealer < Math.min(round, target.dealer)) { count.dealer++; await step(); }
        }
    }

    // 席の順番に、増えたカードを1枚ずつ出す
    for (let i = 0; i < count.seats.length; i++) {
        while (count.seats[i] < target.seats[i]) { count.seats[i]++; await step(); }
    }

    // ディーラー：みんなが終わってから、裏のカードをめくり、そのあと引いたカードを1枚ずつ出す
    if (hideHole) {
        hideHole = false;
        await step();
    }
    while (count.dealer < target.dealer) { count.dealer++; await step(); }

    animating = false;
    show(view);
}

// 状態をそのまま描いて、「今出している枚数」を覚える
function show(view) {
    render(view);
    lastView = view;
    shown = {
        seats: view.seats.map(s => s.cards.length),
        dealer: view.dealer.cards.length,
        dealerHidden: view.dealer.cards.some(c => c.hidden)
    };
}

// サーバーから新しい状態が届いた時
function handleView(view) {
    if (animating) {
        pending = view; // 演出中なら、終わってから描く
        return;
    }
    // 最初に開いた時・次のゲームに進んでカードが減った時は、演出なしでそのまま描く
    const fewer = shown && (view.dealer.cards.length < shown.dealer
        || view.seats.some((s, i) => s.cards.length < shown.seats[i]));
    const more = shown && (view.dealer.cards.length > shown.dealer
        || view.seats.some((s, i) => s.cards.length > shown.seats[i])
        || (view.phase === 'RESULT' && shown.dealerHidden));
    if (!shown || fewer || !more) {
        show(view);
        return;
    }
    animateTo(view).then(() => {
        if (pending) {
            const next = pending;
            pending = null;
            handleView(next);
        }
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
            handleView(await response.json());
        }
    } catch (e) {
        // 通信に失敗しても、次の回でまた試す
    }
    setTimeout(poll, POLL_INTERVAL); // 終わってから次を予約する（通信が遅い時に重ならないように）
}

// POSTで送る（ベット・行動・チップを戻す で共通）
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
        handleView(data);
    } catch (e) {
        errorMsg.textContent = '通信に失敗しました';
    } finally {
        sending = false;
    }
}

// ---------- ベット（1人で遊ぶの bet.js と同じ：チップを置いて賭ける） ----------

const chipButtons = document.querySelectorAll('#chips .chip');
const stackedArea = document.getElementById('stacked');
const betAmountView = document.getElementById('betAmount');
const betBtn = document.getElementById('betBtn');
let stack = []; // 置いたチップを順番に覚えておく配列（例：[50, 25, 25]）

function stackTotal() {
    return stack.reduce((sum, v) => sum + v, 0);
}

// 置いたチップと賭け金の表示を、今の stack に合わせる
function renderBet() {
    // 所持チップが減って上限を超えたら、置いたチップを空にする
    if (stackTotal() > maxBet) stack = [];
    const bet = stackTotal();
    betAmountView.textContent = bet.toLocaleString();

    stackedArea.innerHTML = '';
    if (stack.length === 0) {
        stackedArea.innerHTML = '<span class="small" style="color:var(--muted)">チップなし</span>';
    }
    stack.forEach((value, index) => {
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'chip c' + value;
        btn.textContent = value;
        btn.title = '1枚戻す';
        btn.addEventListener('click', () => {
            stack.splice(index, 1); // その1枚を取り除く
            renderBet();
        });
        stackedArea.appendChild(btn);
    });

    // 所持チップを超えるチップは押せないようにする
    chipButtons.forEach(btn => {
        btn.disabled = bet + Number(btn.dataset.chip) > maxBet;
    });
    betBtn.disabled = bet < 1 || bet > maxBet || sending;
}

// チップを押した時
chipButtons.forEach(btn => {
    btn.addEventListener('click', () => {
        stack.push(Number(btn.dataset.chip));
        renderBet();
    });
});

// クリア
document.getElementById('clearBtn').addEventListener('click', () => {
    stack = [];
    renderBet();
});

// オールイン：大きいチップから順に、所持チップぴったりになるまで積む
document.getElementById('allInBtn').addEventListener('click', () => {
    stack = [];
    let rest = maxBet;
    for (const value of [500, 250, 100, 50, 25, 10, 5]) {
        while (rest >= value) {
            stack.push(value);
            rest -= value;
        }
    }
    if (rest > 0) stack.push(rest); // 5未満の端数もそのまま積む
    renderBet();
});

// ベットする
betBtn.addEventListener('click', () => {
    const amount = stackTotal();
    if (amount < 1 || amount > maxBet) return;
    post('bet', 'amount=' + amount);
});

// ---------- 行動ボタン・チップを戻す ----------

actionButtons.forEach(btn => {
    btn.addEventListener('click', () => {
        post('action', 'action=' + encodeURIComponent(btn.dataset.action));
    });
});

// チップを初期額に戻す（チップが0の時だけ出るボタン）
document.getElementById('resetBtn').addEventListener('click', () => {
    post('reset', '');
});

poll(); // 開いたらすぐ1回目
