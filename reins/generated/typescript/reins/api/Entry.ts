import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {EntryKind, EntryKind_JsonCodec, EntryKind_UEBACodec} from './EntryKind.js'

export class Entry implements BaboonGeneratedLatest {
    private readonly _at: string;
    private readonly _kind: EntryKind;
    private readonly _label: string;
    private readonly _text: string;
    private readonly _cut: boolean;
    private readonly _failed: boolean;

    constructor(at: string, kind: EntryKind, label: string, text: string, cut: boolean, failed: boolean) {
        this._at = at
        this._kind = kind
        this._label = label
        this._text = text
        this._cut = cut
        this._failed = failed
    }

    public get at(): string {
        return this._at;
    }
    public get kind(): EntryKind {
        return this._kind;
    }
    public get label(): string {
        return this._label;
    }
    public get text(): string {
        return this._text;
    }
    public get cut(): boolean {
        return this._cut;
    }
    public get failed(): boolean {
        return this._failed;
    }

    public toJSON(): Record<string, unknown> {
        return {
            at: this._at,
            kind: this._kind,
            label: this._label,
            text: this._text,
            cut: this._cut,
            failed: this._failed
        };
    }

    public with(overrides: {at?: string; kind?: EntryKind; label?: string; text?: string; cut?: boolean; failed?: boolean}): Entry {
        return new Entry(
            'at' in overrides ? overrides.at! : this._at,
            'kind' in overrides ? overrides.kind! : this._kind,
            'label' in overrides ? overrides.label! : this._label,
            'text' in overrides ? overrides.text! : this._text,
            'cut' in overrides ? overrides.cut! : this._cut,
            'failed' in overrides ? overrides.failed! : this._failed
        );
    }

    public static fromPlain(obj: {at: string; kind: EntryKind; label: string; text: string; cut: boolean; failed: boolean}): Entry {
        return new Entry(
            obj.at,
            obj.kind,
            obj.label,
            obj.text,
            obj.cut,
            obj.failed
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Entry.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Entry.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Entry'
    public baboonTypeIdentifier() {
        return Entry.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Entry.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Entry.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Entry.BaboonMinReaderVersions
    }
    public static jsonCodec(): Entry_JsonCodec {
        return Entry_JsonCodec.instance
    }
    public static binCodec(): Entry_UEBACodec {
        return Entry_UEBACodec.instance
    }
}

export class Entry_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Entry): unknown {
        if (this !== Entry_JsonCodec.lazyInstance.value) {
          return Entry_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "at": value.at,
            "kind": EntryKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.kind),
            "label": value.label,
            "text": value.text,
            "cut": value.cut,
            "failed": value.failed,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Entry {
        if (this !== Entry_JsonCodec .lazyInstance.value) {
            return Entry_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Entry (
            obj["at"] as string,
            EntryKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]),
            obj["label"] as string,
            obj["text"] as string,
            obj["cut"] as boolean,
            obj["failed"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Entry_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Entry_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Entry'
    public baboonTypeIdentifier() {
        return Entry_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Entry_JsonCodec())
    public static get instance(): Entry_JsonCodec {
        return Entry_JsonCodec.lazyInstance.value
    }
}

export class Entry_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Entry, writer: BaboonBinWriter): void {
        if (this !== Entry_UEBACodec.lazyInstance.value) {
            Entry_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.at);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                EntryKind_UEBACodec.instance.encode(ctx, value.kind, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.label);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.cut);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.failed);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.at);
            EntryKind_UEBACodec.instance.encode(ctx, value.kind, writer);
            BinTools.writeString(writer, value.label);
            BinTools.writeString(writer, value.text);
            BinTools.writeBool(writer, value.cut);
            BinTools.writeBool(writer, value.failed);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Entry {
        if (this !== Entry_UEBACodec .lazyInstance.value) {
            return Entry_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const at = BinTools.readString(reader);
        const kind = EntryKind_UEBACodec.instance.decode(ctx, reader);
        const label = BinTools.readString(reader);
        const text = BinTools.readString(reader);
        const cut = BinTools.readBool(reader);
        const failed = BinTools.readBool(reader);
        return new Entry(
            at,
            kind,
            label,
            text,
            cut,
            failed,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Entry_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Entry_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Entry'
    public baboonTypeIdentifier() {
        return Entry_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Entry_UEBACodec())
    public static get instance(): Entry_UEBACodec {
        return Entry_UEBACodec.lazyInstance.value
    }
}