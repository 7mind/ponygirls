#!/usr/bin/env python3
"""Bind the pinned generator's primitive reads to bounded, compact-only transport reads."""
from pathlib import Path
import sys


def replace_once(text: str, original: str, replacement: str) -> str:
    if text.count(original) != 1:
        raise ValueError(f'Unexpected Baboon runtime: {original!r}')
    return text.replace(original, replacement)


def prepare(root: Path) -> None:
    for path in (root / 'scala').glob('*/**/*.scala'):
        text = path.read_text()
        for original, replacement in (
            ('this.readIndexCount(ctx, wire)', '_root_.ponygirls.wire.Ueba.header(wire)'),
            ('BaboonBinTools.readString(wire)', '_root_.ponygirls.wire.Ueba.string(wire)'),
            ('0 until wire.readInt()', '0 until _root_.ponygirls.wire.Ueba.count(wire)'),
            ('wire.read() == 0', '!_root_.ponygirls.wire.Ueba.flag(wire)'),
            ('wire.readBoolean()', '_root_.ponygirls.wire.Ueba.flag(wire)'),
        ):
            text = text.replace(original, replacement)
        path.write_text(text)

    ts = root / 'typescript'
    for path in ts.glob('*/**/*.ts'):
        text = path.read_text().replace('length: BinTools.readI32(reader)', 'length: BinTools.readCount(reader)')
        text = text.replace('BinTools.readByte(reader) === 0 ?', '!BinTools.readBool(reader) ?')
        path.write_text(text)

    runtime = ts / 'BaboonSharedRuntime.ts'
    text = runtime.read_text()
    # TextEncoder and DataView otherwise normalize invalid JS inputs into different, valid messages.
    for primitive, ts_type, invalid in (
        ('Bool', 'boolean', 'typeof value !== "boolean"'),
        ('I32', 'number', '!Number.isInteger(value) || value < -2147483648 || value > 2147483647'),
        ('I64', 'bigint', 'typeof value !== "bigint" || BigInt.asIntN(64, value) !== value'),
        ('F64', 'number', '!Number.isFinite(value)'),
        ('String', 'string', r'typeof value !== "string" || /[\ud800-\udfff]/u.test(value)'),
        ('Uuid', 'string', 'typeof value !== "string" || !/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i.test(value)'),
    ):
        signature = f'static write{primitive}(writer: BaboonBinWriter, value: {ts_type}): void {{'
        guard = f'if ({invalid}) throw new BaboonEncoderFailure("invalid UEBA {primitive}");'
        text = replace_once(text, signature, f'{signature}\n        {guard}')
    text = replace_once(text, 'const textDecoder = new TextDecoder();', 'const textDecoder = new TextDecoder("utf-8", { fatal: true, ignoreBOM: true });')
    text = replace_once(text, 'const slice = this.buf.slice(this.pos, this.pos + length);', '''if (length < 0 || length > this.remaining()) throw new BaboonDecoderFailure("invalid UEBA byte length");
        const slice = this.buf.slice(this.pos, this.pos + length);''')
    text = replace_once(text, 'length |= (byteRead & 0x7F) << shift;', '''if ((shift === 28 && byteRead > 7) || (shift > 0 && byteRead === 0)) throw new BaboonDecoderFailure("invalid UEBA length");
            length |= (byteRead & 0x7F) << shift;''')
    text = replace_once(text, 'return reader.readF64();', '''const value = reader.readF64();
        if (!Number.isFinite(value)) throw new BaboonDecoderFailure("invalid UEBA F64");
        return value;''')
    text = replace_once(text, 'return reader.readByte() !== 0;', '''const flag = reader.readByte();
        if (flag > 1) throw new BaboonDecoderFailure("invalid UEBA flag");
        return flag === 1;
    }

    static readCount(reader: BaboonBinReader): number {
        const length = reader.readI32();
        if (length < 0 || length > reader.remaining()) throw new BaboonDecoderFailure("invalid UEBA collection length");
        return length;''')
    text = replace_once(text, 'if ((header & 1) === 0) return 0;', '''if (header !== 0) throw new BaboonDecoderFailure("expected compact UEBA");
        if ((header & 1) === 0) return 0;''')
    runtime.write_text(text + Path(__file__).with_name('ueba.ts.inc').read_text())


if __name__ == '__main__':
    prepare(Path(sys.argv[1]))
