import { WebSocket } from 'k6/websockets';
import { setTimeout } from 'k6/timers';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

const { port, users } = JSON.parse(open(__ENV.CHAT_FIXTURE));
const rate = Number(__ENV.CHAT_RATE);
const duration = Number(__ENV.CHAT_SECONDS);
const hotRoom = __ENV.CHAT_HOT === 'true';
const repeat = Number(__ENV.CHAT_REPEAT || 1);
const senders = hotRoom ? users.filter(user => user.roomId === users[0].roomId) : users;
const messageMs = new Trend('chat_message_ms', true);
const unreadMs = new Trend('chat_unread_ms', true);
const missing = new Counter('chat_missing');
const received = new Counter('chat_received');
const sent = new Counter('chat_sent');
const failures = new Counter('chat_failures');

export const options = {
    scenarios: { chat: { executor: 'per-vu-iterations', vus: users.length, iterations: 1, maxDuration: '10m' } },
    summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max', 'count'],
    thresholds: { chat_failures: ['count==0'], chat_missing: ['count==0'] },
};

export function setup() {
    const connectsAt = Date.now() + 1000;
    return { connectsAt, startsAt: connectsAt + users.length * 40 + 10000 };
}

function frame(command, headers, body = '') {
    return command + '\n' + Object.entries(headers).map(([key, value]) => key + ':' + value).join('\n')
        + '\n\n' + body + '\0';
}

export default function ({ connectsAt, startsAt }) {
    const index = exec.vu.idInTest - 1;
    setTimeout(() => runUser(users[index], startsAt), Math.max(0, connectsAt + index * 40 - Date.now()));
}

function runUser(user, startsAt) {
    const socket = new WebSocket('ws://127.0.0.1:' + port + '/ws/chat/websocket');
    const messageSendTimes = new Map();
    const notificationReceiveTimes = new Map();
    const pairedIds = new Set();
    const times = [];
    let expected = 0;
    let finished = false;
    let ready = false;
    const reported = new Set();
    function fail(reason) {
        failures.add(1);
        if (reported.has(reason)) return;
        reported.add(reason);
        console.warn('chat fixture user ' + user.id + ': ' + reason);
    }
    function recordUnreadWhenPaired(id) {
        if (messageSendTimes.has(id) && notificationReceiveTimes.has(id) && !pairedIds.has(id)) {
            unreadMs.add(notificationReceiveTimes.get(id) - messageSendTimes.get(id));
            pairedIds.add(id);
        }
    }
    const windowMs = duration * 1000;
    const cycleMs = windowMs + 4000;
    for (let run = 0; run < repeat; run++) {
        for (let slot = 0; slot < rate * duration; slot++) {
            const sender = senders[slot % senders.length];
            if (sender.roomId !== user.roomId) continue;
            if (sender.id === user.id) {
                times.push([run * rate * duration + slot, startsAt + run * cycleMs + slot * 1000 / rate]);
            } else {
                expected++;
            }
        }
    }

    socket.addEventListener('open', () => socket.send(frame('CONNECT', {
        'accept-version': '1.2', host: 'localhost', Authorization: 'Bearer ' + user.token,
    })));
    socket.addEventListener('error', event => fail('socket error ' + String(event.error ?? event.message ?? '')));
    socket.addEventListener('close', event => { if (!finished) fail('early close ' + event.code); });
    socket.addEventListener('message', event => {
        for (const packet of event.data.split('\0')) {
            const [header, body] = packet.trimStart().split('\n\n', 2);
            if (header.startsWith('CONNECTED') && !ready) {
                const subscriptions = ['/user/queue/chat-events', '/user/queue/chat-errors'];
                subscriptions.forEach((destination, id) => socket.send(frame('SUBSCRIBE', { id, destination })));
                ready = true;
                continue;
            }
            if (header.startsWith('ERROR') || header.includes('/queue/chat-errors')) {
                fail('STOMP error ' + (body || header.split('\n')[0]));
                continue;
            }
            if (!header.startsWith('MESSAGE') || !body) continue;
            const payload = JSON.parse(body);
            const id = payload.messageId;
            if (payload.type === 'MESSAGE' && payload.senderId !== user.publicId && typeof payload.message === 'string') {
                if (messageSendTimes.has(id)) {
                    fail('duplicate message');
                    continue;
                }
                const sentAt = Number(payload.message.split('|')[2]);
                messageSendTimes.set(id, sentAt);
                messageMs.add(Date.now() - sentAt);
                recordUnreadWhenPaired(id);
            } else if (payload.type === 'NOTIFICATION') {
                if (!Number.isInteger(id) || !Number.isInteger(payload.unreadCount)
                    || !Number.isInteger(payload.totalUnreadCount)) {
                    fail('invalid unread update');
                    continue;
                }
                if (notificationReceiveTimes.has(id)) {
                    fail('duplicate unread update');
                    continue;
                }
                notificationReceiveTimes.set(id, Date.now());
                recordUnreadWhenPaired(id);
            }
        }
    });
    setTimeout(() => { if (!ready) fail('STOMP CONNECT timed out'); }, Math.max(0, startsAt - Date.now() - 1000));
    for (const [id, at] of times) {
        setTimeout(() => {
            if (!ready || socket.readyState !== WebSocket.OPEN) {
                fail('send while disconnected');
                return;
            }
            socket.send(frame('SEND', { destination: '/app/chat/send', 'content-type': 'application/json' },
                JSON.stringify({ roomId: user.roomId, message: 'load|' + id + '|' + Date.now() })));
            sent.add(1);
        }, Math.max(0, at - Date.now()));
    }
    setTimeout(() => {
        finished = true;
        received.add(messageSendTimes.size);
        missing.add(Math.abs(expected - messageSendTimes.size) + Math.abs(expected - notificationReceiveTimes.size));
        if (pairedIds.size < Math.min(messageSendTimes.size, notificationReceiveTimes.size)) {
            fail('message and unread update IDs do not match');
        }
        failures.add(0);
        socket.close();
    }, Math.max(0, startsAt + repeat * cycleMs - Date.now()));
}

export function handleSummary(data) {
    const keys = ['chat_message_ms', 'chat_unread_ms', 'chat_missing', 'chat_received', 'chat_sent', 'chat_failures'];
    return { stdout: JSON.stringify(Object.fromEntries(keys.map(key => [key, data.metrics[key]?.values]))) + '\n' };
}
