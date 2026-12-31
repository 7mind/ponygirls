import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class RetryFailedCounts implements BaboonGeneratedLatest {
    private readonly _eligibleCurrentFailed: bigint;
    private readonly _supersededRevisionFailed: bigint;
    private readonly _obsoleteProfileFailed: bigint;
    private readonly _supersededRevisionAndProfileFailed: bigint;
    private readonly _unchangedQueued: bigint;
    private readonly _unchangedRunning: bigint;
    private readonly _unchangedComplete: bigint;

    constructor(eligibleCurrentFailed: bigint, supersededRevisionFailed: bigint, obsoleteProfileFailed: bigint, supersededRevisionAndProfileFailed: bigint, unchangedQueued: bigint, unchangedRunning: bigint, unchangedComplete: bigint) {
        this._eligibleCurrentFailed = eligibleCurrentFailed
        this._supersededRevisionFailed = supersededRevisionFailed
        this._obsoleteProfileFailed = obsoleteProfileFailed
        this._supersededRevisionAndProfileFailed = supersededRevisionAndProfileFailed
        this._unchangedQueued = unchangedQueued
        this._unchangedRunning = unchangedRunning
        this._unchangedComplete = unchangedComplete
    }

    public get eligibleCurrentFailed(): bigint {
        return this._eligibleCurrentFailed;
    }
    public get supersededRevisionFailed(): bigint {
        return this._supersededRevisionFailed;
    }
    public get obsoleteProfileFailed(): bigint {
        return this._obsoleteProfileFailed;
    }
    public get supersededRevisionAndProfileFailed(): bigint {
        return this._supersededRevisionAndProfileFailed;
    }
    public get unchangedQueued(): bigint {
        return this._unchangedQueued;
    }
    public get unchangedRunning(): bigint {
        return this._unchangedRunning;
    }
    public get unchangedComplete(): bigint {
        return this._unchangedComplete;
    }

    public toJSON(): Record<string, unknown> {
        return {
            eligibleCurrentFailed: this._eligibleCurrentFailed,
            supersededRevisionFailed: this._supersededRevisionFailed,
            obsoleteProfileFailed: this._obsoleteProfileFailed,
            supersededRevisionAndProfileFailed: this._supersededRevisionAndProfileFailed,
            unchangedQueued: this._unchangedQueued,
            unchangedRunning: this._unchangedRunning,
            unchangedComplete: this._unchangedComplete
        };
    }

    public with(overrides: {eligibleCurrentFailed?: bigint; supersededRevisionFailed?: bigint; obsoleteProfileFailed?: bigint; supersededRevisionAndProfileFailed?: bigint; unchangedQueued?: bigint; unchangedRunning?: bigint; unchangedComplete?: bigint}): RetryFailedCounts {
        return new RetryFailedCounts(
            'eligibleCurrentFailed' in overrides ? overrides.eligibleCurrentFailed! : this._eligibleCurrentFailed,
            'supersededRevisionFailed' in overrides ? overrides.supersededRevisionFailed! : this._supersededRevisionFailed,
            'obsoleteProfileFailed' in overrides ? overrides.obsoleteProfileFailed! : this._obsoleteProfileFailed,
            'supersededRevisionAndProfileFailed' in overrides ? overrides.supersededRevisionAndProfileFailed! : this._supersededRevisionAndProfileFailed,
            'unchangedQueued' in overrides ? overrides.unchangedQueued! : this._unchangedQueued,
            'unchangedRunning' in overrides ? overrides.unchangedRunning! : this._unchangedRunning,
            'unchangedComplete' in overrides ? overrides.unchangedComplete! : this._unchangedComplete
        );
    }

    public static fromPlain(obj: {eligibleCurrentFailed: bigint; supersededRevisionFailed: bigint; obsoleteProfileFailed: bigint; supersededRevisionAndProfileFailed: bigint; unchangedQueued: bigint; unchangedRunning: bigint; unchangedComplete: bigint}): RetryFailedCounts {
        return new RetryFailedCounts(
            obj.eligibleCurrentFailed,
            obj.supersededRevisionFailed,
            obj.obsoleteProfileFailed,
            obj.supersededRevisionAndProfileFailed,
            obj.unchangedQueued,
            obj.unchangedRunning,
            obj.unchangedComplete
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RetryFailedCounts.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RetryFailedCounts.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RetryFailedCounts'
    public baboonTypeIdentifier() {
        return RetryFailedCounts.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return RetryFailedCounts.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return RetryFailedCounts.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return RetryFailedCounts.BaboonMinReaderVersions
    }
    public static jsonCodec(): RetryFailedCounts_JsonCodec {
        return RetryFailedCounts_JsonCodec.instance
    }
    public static binCodec(): RetryFailedCounts_UEBACodec {
        return RetryFailedCounts_UEBACodec.instance
    }
}

export class RetryFailedCounts_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RetryFailedCounts): unknown {
        if (this !== RetryFailedCounts_JsonCodec.lazyInstance.value) {
          return RetryFailedCounts_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "eligibleCurrentFailed": value.eligibleCurrentFailed.toString(),
            "supersededRevisionFailed": value.supersededRevisionFailed.toString(),
            "obsoleteProfileFailed": value.obsoleteProfileFailed.toString(),
            "supersededRevisionAndProfileFailed": value.supersededRevisionAndProfileFailed.toString(),
            "unchangedQueued": value.unchangedQueued.toString(),
            "unchangedRunning": value.unchangedRunning.toString(),
            "unchangedComplete": value.unchangedComplete.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RetryFailedCounts {
        if (this !== RetryFailedCounts_JsonCodec .lazyInstance.value) {
            return RetryFailedCounts_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RetryFailedCounts (
            BaboonJsonDecode.i64(obj["eligibleCurrentFailed"]),
            BaboonJsonDecode.i64(obj["supersededRevisionFailed"]),
            BaboonJsonDecode.i64(obj["obsoleteProfileFailed"]),
            BaboonJsonDecode.i64(obj["supersededRevisionAndProfileFailed"]),
            BaboonJsonDecode.i64(obj["unchangedQueued"]),
            BaboonJsonDecode.i64(obj["unchangedRunning"]),
            BaboonJsonDecode.i64(obj["unchangedComplete"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RetryFailedCounts_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RetryFailedCounts_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RetryFailedCounts'
    public baboonTypeIdentifier() {
        return RetryFailedCounts_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetryFailedCounts_JsonCodec())
    public static get instance(): RetryFailedCounts_JsonCodec {
        return RetryFailedCounts_JsonCodec.lazyInstance.value
    }
}

export class RetryFailedCounts_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RetryFailedCounts, writer: BaboonBinWriter): void {
        if (this !== RetryFailedCounts_UEBACodec.lazyInstance.value) {
            RetryFailedCounts_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.eligibleCurrentFailed);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.supersededRevisionFailed);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.obsoleteProfileFailed);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.supersededRevisionAndProfileFailed);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.unchangedQueued);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.unchangedRunning);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.unchangedComplete);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.eligibleCurrentFailed);
            BinTools.writeI64(writer, value.supersededRevisionFailed);
            BinTools.writeI64(writer, value.obsoleteProfileFailed);
            BinTools.writeI64(writer, value.supersededRevisionAndProfileFailed);
            BinTools.writeI64(writer, value.unchangedQueued);
            BinTools.writeI64(writer, value.unchangedRunning);
            BinTools.writeI64(writer, value.unchangedComplete);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RetryFailedCounts {
        if (this !== RetryFailedCounts_UEBACodec .lazyInstance.value) {
            return RetryFailedCounts_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const eligibleCurrentFailed = BinTools.readI64(reader);
        const supersededRevisionFailed = BinTools.readI64(reader);
        const obsoleteProfileFailed = BinTools.readI64(reader);
        const supersededRevisionAndProfileFailed = BinTools.readI64(reader);
        const unchangedQueued = BinTools.readI64(reader);
        const unchangedRunning = BinTools.readI64(reader);
        const unchangedComplete = BinTools.readI64(reader);
        return new RetryFailedCounts(
            eligibleCurrentFailed,
            supersededRevisionFailed,
            obsoleteProfileFailed,
            supersededRevisionAndProfileFailed,
            unchangedQueued,
            unchangedRunning,
            unchangedComplete,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RetryFailedCounts_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RetryFailedCounts_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RetryFailedCounts'
    public baboonTypeIdentifier() {
        return RetryFailedCounts_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetryFailedCounts_UEBACodec())
    public static get instance(): RetryFailedCounts_UEBACodec {
        return RetryFailedCounts_UEBACodec.lazyInstance.value
    }
}