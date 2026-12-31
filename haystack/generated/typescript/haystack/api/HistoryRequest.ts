import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class HistoryRequest implements BaboonGeneratedLatest {
    private readonly _key: string;

    constructor(key: string) {
        this._key = key
    }

    public get key(): string {
        return this._key;
    }

    public toJSON(): Record<string, unknown> {
        return {
            key: this._key
        };
    }

    public with(overrides: {key?: string}): HistoryRequest {
        return new HistoryRequest(
            'key' in overrides ? overrides.key! : this._key
        );
    }

    public static fromPlain(obj: {key: string}): HistoryRequest {
        return new HistoryRequest(
            obj.key
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return HistoryRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return HistoryRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#HistoryRequest'
    public baboonTypeIdentifier() {
        return HistoryRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return HistoryRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return HistoryRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return HistoryRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): HistoryRequest_JsonCodec {
        return HistoryRequest_JsonCodec.instance
    }
    public static binCodec(): HistoryRequest_UEBACodec {
        return HistoryRequest_UEBACodec.instance
    }
}

export class HistoryRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: HistoryRequest): unknown {
        if (this !== HistoryRequest_JsonCodec.lazyInstance.value) {
          return HistoryRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "key": value.key,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): HistoryRequest {
        if (this !== HistoryRequest_JsonCodec .lazyInstance.value) {
            return HistoryRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new HistoryRequest (
            obj["key"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return HistoryRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return HistoryRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#HistoryRequest'
    public baboonTypeIdentifier() {
        return HistoryRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new HistoryRequest_JsonCodec())
    public static get instance(): HistoryRequest_JsonCodec {
        return HistoryRequest_JsonCodec.lazyInstance.value
    }
}

export class HistoryRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: HistoryRequest, writer: BaboonBinWriter): void {
        if (this !== HistoryRequest_UEBACodec.lazyInstance.value) {
            HistoryRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.key);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.key);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): HistoryRequest {
        if (this !== HistoryRequest_UEBACodec .lazyInstance.value) {
            return HistoryRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const key = BinTools.readString(reader);
        return new HistoryRequest(
            key,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return HistoryRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return HistoryRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#HistoryRequest'
    public baboonTypeIdentifier() {
        return HistoryRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new HistoryRequest_UEBACodec())
    public static get instance(): HistoryRequest_UEBACodec {
        return HistoryRequest_UEBACodec.lazyInstance.value
    }
}