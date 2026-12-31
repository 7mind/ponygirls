import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RetryFailedCounts, RetryFailedCounts_JsonCodec, RetryFailedCounts_UEBACodec} from './RetryFailedCounts.js'

export class RetryFailedResult implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _targetProfile: string;
    private readonly _retried: bigint;
    private readonly _counts: RetryFailedCounts;

    constructor(requestId: string, targetProfile: string, retried: bigint, counts: RetryFailedCounts) {
        this._requestId = requestId
        this._targetProfile = targetProfile
        this._retried = retried
        this._counts = counts
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get retried(): bigint {
        return this._retried;
    }
    public get counts(): RetryFailedCounts {
        return this._counts;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            targetProfile: this._targetProfile,
            retried: this._retried,
            counts: this._counts
        };
    }

    public with(overrides: {requestId?: string; targetProfile?: string; retried?: bigint; counts?: RetryFailedCounts}): RetryFailedResult {
        return new RetryFailedResult(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'retried' in overrides ? overrides.retried! : this._retried,
            'counts' in overrides ? overrides.counts! : this._counts
        );
    }

    public static fromPlain(obj: {requestId: string; targetProfile: string; retried: bigint; counts: RetryFailedCounts}): RetryFailedResult {
        return new RetryFailedResult(
            obj.requestId,
            obj.targetProfile,
            obj.retried,
            obj.counts
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RetryFailedResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RetryFailedResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RetryFailedResult'
    public baboonTypeIdentifier() {
        return RetryFailedResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return RetryFailedResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return RetryFailedResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return RetryFailedResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): RetryFailedResult_JsonCodec {
        return RetryFailedResult_JsonCodec.instance
    }
    public static binCodec(): RetryFailedResult_UEBACodec {
        return RetryFailedResult_UEBACodec.instance
    }
}

export class RetryFailedResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RetryFailedResult): unknown {
        if (this !== RetryFailedResult_JsonCodec.lazyInstance.value) {
          return RetryFailedResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "targetProfile": value.targetProfile,
            "retried": value.retried.toString(),
            "counts": RetryFailedCounts_JsonCodec.instance.encode(BaboonCodecContext.Default, value.counts),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RetryFailedResult {
        if (this !== RetryFailedResult_JsonCodec .lazyInstance.value) {
            return RetryFailedResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RetryFailedResult (
            obj["requestId"] as string,
            obj["targetProfile"] as string,
            BaboonJsonDecode.i64(obj["retried"]),
            RetryFailedCounts_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["counts"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RetryFailedResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RetryFailedResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RetryFailedResult'
    public baboonTypeIdentifier() {
        return RetryFailedResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetryFailedResult_JsonCodec())
    public static get instance(): RetryFailedResult_JsonCodec {
        return RetryFailedResult_JsonCodec.lazyInstance.value
    }
}

export class RetryFailedResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RetryFailedResult, writer: BaboonBinWriter): void {
        if (this !== RetryFailedResult_UEBACodec.lazyInstance.value) {
            RetryFailedResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI64(buffer, value.retried);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                RetryFailedCounts_UEBACodec.instance.encode(ctx, value.counts, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 57)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeString(writer, value.targetProfile);
            BinTools.writeI64(writer, value.retried);
            RetryFailedCounts_UEBACodec.instance.encode(ctx, value.counts, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RetryFailedResult {
        if (this !== RetryFailedResult_UEBACodec .lazyInstance.value) {
            return RetryFailedResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const targetProfile = BinTools.readString(reader);
        const retried = BinTools.readI64(reader);
        const counts = RetryFailedCounts_UEBACodec.instance.decode(ctx, reader);
        return new RetryFailedResult(
            requestId,
            targetProfile,
            retried,
            counts,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RetryFailedResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RetryFailedResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RetryFailedResult'
    public baboonTypeIdentifier() {
        return RetryFailedResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetryFailedResult_UEBACodec())
    public static get instance(): RetryFailedResult_UEBACodec {
        return RetryFailedResult_UEBACodec.lazyInstance.value
    }
}