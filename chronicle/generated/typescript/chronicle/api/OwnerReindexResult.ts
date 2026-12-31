import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class OwnerReindexResult implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _targetProfile: string;
    private readonly _heads: bigint;
    private readonly _queued: bigint;
    private readonly _alreadyCurrent: bigint;
    private readonly _invalidatedClaims: bigint;

    constructor(requestId: string, targetProfile: string, heads: bigint, queued: bigint, alreadyCurrent: bigint, invalidatedClaims: bigint) {
        this._requestId = requestId
        this._targetProfile = targetProfile
        this._heads = heads
        this._queued = queued
        this._alreadyCurrent = alreadyCurrent
        this._invalidatedClaims = invalidatedClaims
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get heads(): bigint {
        return this._heads;
    }
    public get queued(): bigint {
        return this._queued;
    }
    public get alreadyCurrent(): bigint {
        return this._alreadyCurrent;
    }
    public get invalidatedClaims(): bigint {
        return this._invalidatedClaims;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            targetProfile: this._targetProfile,
            heads: this._heads,
            queued: this._queued,
            alreadyCurrent: this._alreadyCurrent,
            invalidatedClaims: this._invalidatedClaims
        };
    }

    public with(overrides: {requestId?: string; targetProfile?: string; heads?: bigint; queued?: bigint; alreadyCurrent?: bigint; invalidatedClaims?: bigint}): OwnerReindexResult {
        return new OwnerReindexResult(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'heads' in overrides ? overrides.heads! : this._heads,
            'queued' in overrides ? overrides.queued! : this._queued,
            'alreadyCurrent' in overrides ? overrides.alreadyCurrent! : this._alreadyCurrent,
            'invalidatedClaims' in overrides ? overrides.invalidatedClaims! : this._invalidatedClaims
        );
    }

    public static fromPlain(obj: {requestId: string; targetProfile: string; heads: bigint; queued: bigint; alreadyCurrent: bigint; invalidatedClaims: bigint}): OwnerReindexResult {
        return new OwnerReindexResult(
            obj.requestId,
            obj.targetProfile,
            obj.heads,
            obj.queued,
            obj.alreadyCurrent,
            obj.invalidatedClaims
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return OwnerReindexResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return OwnerReindexResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#OwnerReindexResult'
    public baboonTypeIdentifier() {
        return OwnerReindexResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return OwnerReindexResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return OwnerReindexResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return OwnerReindexResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): OwnerReindexResult_JsonCodec {
        return OwnerReindexResult_JsonCodec.instance
    }
    public static binCodec(): OwnerReindexResult_UEBACodec {
        return OwnerReindexResult_UEBACodec.instance
    }
}

export class OwnerReindexResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: OwnerReindexResult): unknown {
        if (this !== OwnerReindexResult_JsonCodec.lazyInstance.value) {
          return OwnerReindexResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "targetProfile": value.targetProfile,
            "heads": value.heads.toString(),
            "queued": value.queued.toString(),
            "alreadyCurrent": value.alreadyCurrent.toString(),
            "invalidatedClaims": value.invalidatedClaims.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): OwnerReindexResult {
        if (this !== OwnerReindexResult_JsonCodec .lazyInstance.value) {
            return OwnerReindexResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new OwnerReindexResult (
            obj["requestId"] as string,
            obj["targetProfile"] as string,
            BaboonJsonDecode.i64(obj["heads"]),
            BaboonJsonDecode.i64(obj["queued"]),
            BaboonJsonDecode.i64(obj["alreadyCurrent"]),
            BaboonJsonDecode.i64(obj["invalidatedClaims"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return OwnerReindexResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return OwnerReindexResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#OwnerReindexResult'
    public baboonTypeIdentifier() {
        return OwnerReindexResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new OwnerReindexResult_JsonCodec())
    public static get instance(): OwnerReindexResult_JsonCodec {
        return OwnerReindexResult_JsonCodec.lazyInstance.value
    }
}

export class OwnerReindexResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: OwnerReindexResult, writer: BaboonBinWriter): void {
        if (this !== OwnerReindexResult_UEBACodec.lazyInstance.value) {
            OwnerReindexResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.targetProfile);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.heads);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.queued);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.alreadyCurrent);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.invalidatedClaims);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeString(writer, value.targetProfile);
            BinTools.writeI64(writer, value.heads);
            BinTools.writeI64(writer, value.queued);
            BinTools.writeI64(writer, value.alreadyCurrent);
            BinTools.writeI64(writer, value.invalidatedClaims);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): OwnerReindexResult {
        if (this !== OwnerReindexResult_UEBACodec .lazyInstance.value) {
            return OwnerReindexResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const targetProfile = BinTools.readString(reader);
        const heads = BinTools.readI64(reader);
        const queued = BinTools.readI64(reader);
        const alreadyCurrent = BinTools.readI64(reader);
        const invalidatedClaims = BinTools.readI64(reader);
        return new OwnerReindexResult(
            requestId,
            targetProfile,
            heads,
            queued,
            alreadyCurrent,
            invalidatedClaims,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return OwnerReindexResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return OwnerReindexResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#OwnerReindexResult'
    public baboonTypeIdentifier() {
        return OwnerReindexResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new OwnerReindexResult_UEBACodec())
    public static get instance(): OwnerReindexResult_UEBACodec {
        return OwnerReindexResult_UEBACodec.lazyInstance.value
    }
}