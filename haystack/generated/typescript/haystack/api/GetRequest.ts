import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class GetRequest implements BaboonGeneratedLatest {
    private readonly _key: string;
    private readonly _revision: number | undefined;

    constructor(key: string, revision: number | undefined) {
        this._key = key
        this._revision = revision
    }

    public get key(): string {
        return this._key;
    }
    public get revision(): number | undefined {
        return this._revision;
    }

    public toJSON(): Record<string, unknown> {
        return {
            key: this._key,
            revision: this._revision !== undefined ? this._revision : undefined
        };
    }

    public with(overrides: {key?: string; revision?: number | undefined}): GetRequest {
        return new GetRequest(
            'key' in overrides ? overrides.key! : this._key,
            'revision' in overrides ? overrides.revision! : this._revision
        );
    }

    public static fromPlain(obj: {key: string; revision: number | undefined}): GetRequest {
        return new GetRequest(
            obj.key,
            obj.revision
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return GetRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return GetRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#GetRequest'
    public baboonTypeIdentifier() {
        return GetRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return GetRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return GetRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return GetRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): GetRequest_JsonCodec {
        return GetRequest_JsonCodec.instance
    }
    public static binCodec(): GetRequest_UEBACodec {
        return GetRequest_UEBACodec.instance
    }
}

export class GetRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: GetRequest): unknown {
        if (this !== GetRequest_JsonCodec.lazyInstance.value) {
          return GetRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "key": value.key,
            "revision": value.revision === undefined ? null : value.revision,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): GetRequest {
        if (this !== GetRequest_JsonCodec .lazyInstance.value) {
            return GetRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new GetRequest (
            obj["key"] as string,
            obj["revision"] === undefined || obj["revision"] === null ? undefined : obj["revision"] === undefined || obj["revision"] === null ? undefined : BaboonJsonDecode.i32(obj["revision"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return GetRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return GetRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#GetRequest'
    public baboonTypeIdentifier() {
        return GetRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GetRequest_JsonCodec())
    public static get instance(): GetRequest_JsonCodec {
        return GetRequest_JsonCodec.lazyInstance.value
    }
}

export class GetRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: GetRequest, writer: BaboonBinWriter): void {
        if (this !== GetRequest_UEBACodec.lazyInstance.value) {
            GetRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.revision === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.revision);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.key);
            if (value.revision === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.revision);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): GetRequest {
        if (this !== GetRequest_UEBACodec .lazyInstance.value) {
            return GetRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const key = BinTools.readString(reader);
        const revision = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        return new GetRequest(
            key,
            revision,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return GetRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return GetRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#GetRequest'
    public baboonTypeIdentifier() {
        return GetRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GetRequest_UEBACodec())
    public static get instance(): GetRequest_UEBACodec {
        return GetRequest_UEBACodec.lazyInstance.value
    }
}