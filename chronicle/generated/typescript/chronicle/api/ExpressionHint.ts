import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ExpressionHintKind, ExpressionHintKind_JsonCodec, ExpressionHintKind_UEBACodec} from './ExpressionHintKind.js'

export class ExpressionHint implements BaboonGeneratedLatest {
    private readonly _kind: ExpressionHintKind;
    private readonly _label: string;
    private readonly _insertText: string;
    private readonly _caretOffsetUtf16: number;

    constructor(kind: ExpressionHintKind, label: string, insertText: string, caretOffsetUtf16: number) {
        this._kind = kind
        this._label = label
        this._insertText = insertText
        this._caretOffsetUtf16 = caretOffsetUtf16
    }

    public get kind(): ExpressionHintKind {
        return this._kind;
    }
    public get label(): string {
        return this._label;
    }
    public get insertText(): string {
        return this._insertText;
    }
    public get caretOffsetUtf16(): number {
        return this._caretOffsetUtf16;
    }

    public toJSON(): Record<string, unknown> {
        return {
            kind: this._kind,
            label: this._label,
            insertText: this._insertText,
            caretOffsetUtf16: this._caretOffsetUtf16
        };
    }

    public with(overrides: {kind?: ExpressionHintKind; label?: string; insertText?: string; caretOffsetUtf16?: number}): ExpressionHint {
        return new ExpressionHint(
            'kind' in overrides ? overrides.kind! : this._kind,
            'label' in overrides ? overrides.label! : this._label,
            'insertText' in overrides ? overrides.insertText! : this._insertText,
            'caretOffsetUtf16' in overrides ? overrides.caretOffsetUtf16! : this._caretOffsetUtf16
        );
    }

    public static fromPlain(obj: {kind: ExpressionHintKind; label: string; insertText: string; caretOffsetUtf16: number}): ExpressionHint {
        return new ExpressionHint(
            obj.kind,
            obj.label,
            obj.insertText,
            obj.caretOffsetUtf16
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHint.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHint.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHint'
    public baboonTypeIdentifier() {
        return ExpressionHint.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ExpressionHint.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ExpressionHint.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ExpressionHint.BaboonMinReaderVersions
    }
    public static jsonCodec(): ExpressionHint_JsonCodec {
        return ExpressionHint_JsonCodec.instance
    }
    public static binCodec(): ExpressionHint_UEBACodec {
        return ExpressionHint_UEBACodec.instance
    }
}

export class ExpressionHint_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHint): unknown {
        if (this !== ExpressionHint_JsonCodec.lazyInstance.value) {
          return ExpressionHint_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "kind": ExpressionHintKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.kind),
            "label": value.label,
            "insertText": value.insertText,
            "caretOffsetUtf16": value.caretOffsetUtf16,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ExpressionHint {
        if (this !== ExpressionHint_JsonCodec .lazyInstance.value) {
            return ExpressionHint_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ExpressionHint (
            ExpressionHintKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]),
            obj["label"] as string,
            obj["insertText"] as string,
            BaboonJsonDecode.i32(obj["caretOffsetUtf16"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHint_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHint_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHint'
    public baboonTypeIdentifier() {
        return ExpressionHint_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHint_JsonCodec())
    public static get instance(): ExpressionHint_JsonCodec {
        return ExpressionHint_JsonCodec.lazyInstance.value
    }
}

export class ExpressionHint_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHint, writer: BaboonBinWriter): void {
        if (this !== ExpressionHint_UEBACodec.lazyInstance.value) {
            ExpressionHint_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                ExpressionHintKind_UEBACodec.instance.encode(ctx, value.kind, buffer);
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
                BinTools.writeString(buffer, value.insertText);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.caretOffsetUtf16);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ExpressionHintKind_UEBACodec.instance.encode(ctx, value.kind, writer);
            BinTools.writeString(writer, value.label);
            BinTools.writeString(writer, value.insertText);
            BinTools.writeI32(writer, value.caretOffsetUtf16);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ExpressionHint {
        if (this !== ExpressionHint_UEBACodec .lazyInstance.value) {
            return ExpressionHint_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const kind = ExpressionHintKind_UEBACodec.instance.decode(ctx, reader);
        const label = BinTools.readString(reader);
        const insertText = BinTools.readString(reader);
        const caretOffsetUtf16 = BinTools.readI32(reader);
        return new ExpressionHint(
            kind,
            label,
            insertText,
            caretOffsetUtf16,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHint_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHint_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHint'
    public baboonTypeIdentifier() {
        return ExpressionHint_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHint_UEBACodec())
    public static get instance(): ExpressionHint_UEBACodec {
        return ExpressionHint_UEBACodec.lazyInstance.value
    }
}