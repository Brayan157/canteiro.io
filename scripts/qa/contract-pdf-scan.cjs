// Loopback-only protocol fixture. Never use this process to inspect real documents.
const fs = require('node:fs');
const net = require('node:net');

const target = process.argv[2];
const objects = [
    '<< /Type /Catalog /Pages 2 0 R >>',
    '<< /Type /Pages /Count 1 /Kids [3 0 R] >>',
    '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] >>'
];
let document = '%PDF-1.4\n';
const offsets = objects.map((object, index) => {
    const offset = document.length;
    document += `${index + 1} 0 obj\n${object}\nendobj\n`;
    return offset;
});
const xref = document.length;
document += 'xref\n0 4\n0000000000 65535 f \n';
document += offsets.map(offset => String(offset).padStart(10, '0') + ' 00000 n \n').join('');
document += `trailer\n<< /Size 4 /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF\n`;
const fixture = Buffer.from(document, 'ascii');
fs.writeFileSync(target, fixture);

const command = Buffer.from('zINSTREAM\0', 'ascii');
const limit = 10 * 1024 * 1024;
net.createServer(socket => {
    let pending = Buffer.alloc(0);
    let started = false;
    let received = 0;
    let exactFixture = true;
    socket.setTimeout(3000, () => socket.destroy());
    socket.on('error', () => socket.destroy());
    socket.on('data', chunk => {
        pending = Buffer.concat([pending, chunk]);
        if (!started) {
            if (pending.length < command.length) return;
            if (!pending.subarray(0, command.length).equals(command)) return socket.destroy();
            pending = pending.subarray(command.length);
            started = true;
        }
        while (pending.length >= 4) {
            const size = pending.readUInt32BE();
            if (size === 0) {
                return socket.end(exactFixture && received === fixture.length && !fs.existsSync(target + '.offline')
                    ? 'stream: OK\0'
                    : 'stream: QA fixture unavailable or different ERROR\0');
            }
            if (received + size > limit || size > 8192) return socket.destroy();
            if (pending.length < size + 4) return;
            exactFixture &&= fixture.subarray(received, received + size).equals(pending.subarray(4, 4 + size));
            received += size;
            pending = pending.subarray(size + 4);
        }
    });
}).listen(18194, '127.0.0.1');
