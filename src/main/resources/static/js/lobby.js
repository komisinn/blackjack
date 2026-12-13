// G14 ロビー：部屋の一覧を3秒ごとに新しくする（ページを読み直さなくても、新しい部屋が出てくる）

const lobbyBase = document.body.dataset.base;

function escLobby(text) {
    const div = document.createElement('div');
    div.textContent = text;
    return div.innerHTML;
}

async function refreshRooms() {
    try {
        const response = await fetch(lobbyBase + 'multi/api/rooms');
        if (!response.ok) return;
        const rooms = await response.json();
        const tbody = document.getElementById('roomList');
        if (rooms.length === 0) {
            tbody.innerHTML = '<tr><td colspan="5">まだ部屋がありません。作ってみよう</td></tr>';
            return;
        }
        tbody.innerHTML = rooms.map(r => {
            const button = r.people < r.max
                ? `<a class="btn gold mini" href="${lobbyBase}multi/room/${escLobby(r.id)}">入る</a>`
                : '満席';
            return `<tr>
                <td class="num">${escLobby(r.id)}</td>
                <td>${escLobby(r.name)}</td>
                <td>${escLobby(r.aiLevel)}</td>
                <td class="num">${r.people}/${r.max}人</td>
                <td>${button}</td>
            </tr>`;
        }).join('');
    } catch (e) {
        // 通信に失敗しても、次の回でまた試す
    }
}

setInterval(refreshRooms, 3000);
