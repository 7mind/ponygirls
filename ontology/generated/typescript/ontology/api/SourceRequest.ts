import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class SourceRequest implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _after: bigint;
    private readonly _limit: number;

    constructor(scope: string, after: bigint, limit: number) {
        this._scope = scope
        this._after = after
        this._limit = limit
    }

    public get scope(): string {
        return this._scope;
    }
    public get after(): bigint {
        return this._after;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            after: this._after,
            limit: this._limit
        };
    }

    public with(overrides: {scope?: string; after?: bigint; limit?: number}): SourceRequest {
        return new SourceRequest(
            'scope' in overrides ? overrides.scope! : this._scope,
            'after' in overrides ? overrides.after! : this._after,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {scope: string; after: bigint; limit: number}): SourceRequest {
        return new SourceRequest(
            obj.scope,
            obj.after,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return SourceRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return SourceRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#SourceRequest'
    public baboonTypeIdentifier() {
        return SourceRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return SourceRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return SourceRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return SourceRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SourceRequest_JsonCodec {
        return SourceRequest_JsonCodec.instance
    }
    public static binCodec(): SourceRequest_UEBACodec {
        return SourceRequest_UEBACodec.instance
    }
}

export class SourceRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SourceRequest): unknown {
        if (this !== SourceRequest_JsonCodec.lazyInstance.value) {
          return SourceRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "after": value.after.toString(),
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SourceRequest {
        if (this !== SourceRequest_JsonCodec .lazyInstance.value) {
            return SourceRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SourceRequest (
            obj["scope"] as string,
            BaboonJsonDecode.i64(obj["after"]),
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return SourceRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return SourceRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#SourceRequest'
    public baboonTypeIdentifier() {
        return SourceRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SourceRequest_JsonCodec())
    public static get instance(): SourceRequest_JsonCodec {
        return SourceRequest_JsonCodec.lazyInstance.value
    }
}

export class SourceRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SourceRequest, writer: BaboonBinWriter): void {
        if (this !== SourceRequest_UEBACodec.lazyInstance.value) {
            SourceRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.scope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.after);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.scope);
            BinTools.writeI64(writer, value.after);
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SourceRequest {
        if (this !== SourceRequest_UEBACodec .lazyInstance.value) {
            return SourceRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const after = BinTools.readI64(reader);
        const limit = BinTools.readI32(reader);
        return new SourceRequest(
            scope,
            after,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return SourceRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return SourceRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#SourceRequest'
    public baboonTypeIdentifier() {
        return SourceRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SourceRequest_UEBACodec())
    public static get instance(): SourceRequest_UEBACodec {
        return SourceRequest_UEBACodec.lazyInstance.value
    }
}