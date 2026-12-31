import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {PassageSourceSpan, PassageSourceSpan_JsonCodec, PassageSourceSpan_UEBACodec} from './PassageSourceSpan.js'

export class ContextExcerpt implements BaboonGeneratedLatest {
    private readonly _source: PassageSourceSpan;
    private readonly _role: string;
    private readonly _text: string;

    constructor(source: PassageSourceSpan, role: string, text: string) {
        this._source = source
        this._role = role
        this._text = text
    }

    public get source(): PassageSourceSpan {
        return this._source;
    }
    public get role(): string {
        return this._role;
    }
    public get text(): string {
        return this._text;
    }

    public toJSON(): Record<string, unknown> {
        return {
            source: this._source,
            role: this._role,
            text: this._text
        };
    }

    public with(overrides: {source?: PassageSourceSpan; role?: string; text?: string}): ContextExcerpt {
        return new ContextExcerpt(
            'source' in overrides ? overrides.source! : this._source,
            'role' in overrides ? overrides.role! : this._role,
            'text' in overrides ? overrides.text! : this._text
        );
    }

    public static fromPlain(obj: {source: PassageSourceSpan; role: string; text: string}): ContextExcerpt {
        return new ContextExcerpt(
            obj.source,
            obj.role,
            obj.text
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ContextExcerpt.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ContextExcerpt.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ContextExcerpt'
    public baboonTypeIdentifier() {
        return ContextExcerpt.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ContextExcerpt.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ContextExcerpt.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ContextExcerpt.BaboonMinReaderVersions
    }
    public static jsonCodec(): ContextExcerpt_JsonCodec {
        return ContextExcerpt_JsonCodec.instance
    }
    public static binCodec(): ContextExcerpt_UEBACodec {
        return ContextExcerpt_UEBACodec.instance
    }
}

export class ContextExcerpt_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ContextExcerpt): unknown {
        if (this !== ContextExcerpt_JsonCodec.lazyInstance.value) {
          return ContextExcerpt_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "source": PassageSourceSpan_JsonCodec.instance.encode(BaboonCodecContext.Default, value.source),
            "role": value.role,
            "text": value.text,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ContextExcerpt {
        if (this !== ContextExcerpt_JsonCodec .lazyInstance.value) {
            return ContextExcerpt_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ContextExcerpt (
            PassageSourceSpan_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["source"]),
            obj["role"] as string,
            obj["text"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ContextExcerpt_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ContextExcerpt_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ContextExcerpt'
    public baboonTypeIdentifier() {
        return ContextExcerpt_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ContextExcerpt_JsonCodec())
    public static get instance(): ContextExcerpt_JsonCodec {
        return ContextExcerpt_JsonCodec.lazyInstance.value
    }
}

export class ContextExcerpt_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ContextExcerpt, writer: BaboonBinWriter): void {
        if (this !== ContextExcerpt_UEBACodec.lazyInstance.value) {
            ContextExcerpt_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                PassageSourceSpan_UEBACodec.instance.encode(ctx, value.source, buffer);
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
                BinTools.writeString(buffer, value.role);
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            PassageSourceSpan_UEBACodec.instance.encode(ctx, value.source, writer);
            BinTools.writeString(writer, value.role);
            BinTools.writeString(writer, value.text);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ContextExcerpt {
        if (this !== ContextExcerpt_UEBACodec .lazyInstance.value) {
            return ContextExcerpt_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const source = PassageSourceSpan_UEBACodec.instance.decode(ctx, reader);
        const role = BinTools.readString(reader);
        const text = BinTools.readString(reader);
        return new ContextExcerpt(
            source,
            role,
            text,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ContextExcerpt_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ContextExcerpt_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ContextExcerpt'
    public baboonTypeIdentifier() {
        return ContextExcerpt_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ContextExcerpt_UEBACodec())
    public static get instance(): ContextExcerpt_UEBACodec {
        return ContextExcerpt_UEBACodec.lazyInstance.value
    }
}