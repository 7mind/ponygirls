import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class CompletionResult implements BaboonGeneratedLatest {
    private readonly _suggestions: Array<string>;

    constructor(suggestions: Array<string>) {
        this._suggestions = suggestions
    }

    public get suggestions(): Array<string> {
        return this._suggestions;
    }

    public toJSON(): Record<string, unknown> {
        return {
            suggestions: this._suggestions
        };
    }

    public with(overrides: {suggestions?: Array<string>}): CompletionResult {
        return new CompletionResult(
            'suggestions' in overrides ? overrides.suggestions! : this._suggestions
        );
    }

    public static fromPlain(obj: {suggestions: Array<string>}): CompletionResult {
        return new CompletionResult(
            obj.suggestions
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return CompletionResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return CompletionResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#CompletionResult'
    public baboonTypeIdentifier() {
        return CompletionResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return CompletionResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return CompletionResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return CompletionResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): CompletionResult_JsonCodec {
        return CompletionResult_JsonCodec.instance
    }
    public static binCodec(): CompletionResult_UEBACodec {
        return CompletionResult_UEBACodec.instance
    }
}

export class CompletionResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CompletionResult): unknown {
        if (this !== CompletionResult_JsonCodec.lazyInstance.value) {
          return CompletionResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "suggestions": Array.from(value.suggestions),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CompletionResult {
        if (this !== CompletionResult_JsonCodec .lazyInstance.value) {
            return CompletionResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CompletionResult (
            (obj["suggestions"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return CompletionResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return CompletionResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#CompletionResult'
    public baboonTypeIdentifier() {
        return CompletionResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CompletionResult_JsonCodec())
    public static get instance(): CompletionResult_JsonCodec {
        return CompletionResult_JsonCodec.lazyInstance.value
    }
}

export class CompletionResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CompletionResult, writer: BaboonBinWriter): void {
        if (this !== CompletionResult_UEBACodec.lazyInstance.value) {
            CompletionResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.suggestions).length);
            for (const item of value.suggestions) {
                BinTools.writeString(buffer, item);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.suggestions).length);
            for (const item of value.suggestions) {
                BinTools.writeString(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CompletionResult {
        if (this !== CompletionResult_UEBACodec .lazyInstance.value) {
            return CompletionResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const suggestions = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new CompletionResult(
            suggestions,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return CompletionResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return CompletionResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#CompletionResult'
    public baboonTypeIdentifier() {
        return CompletionResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CompletionResult_UEBACodec())
    public static get instance(): CompletionResult_UEBACodec {
        return CompletionResult_UEBACodec.lazyInstance.value
    }
}