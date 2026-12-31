import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RetryFailedCounts, RetryFailedCounts_JsonCodec, RetryFailedCounts_UEBACodec} from './RetryFailedCounts.js'

export class RetryFailedPlan implements BaboonGeneratedLatest {
    private readonly _targetProfile: string;
    private readonly _selectionHash: string;
    private readonly _counts: RetryFailedCounts;

    constructor(targetProfile: string, selectionHash: string, counts: RetryFailedCounts) {
        this._targetProfile = targetProfile
        this._selectionHash = selectionHash
        this._counts = counts
    }

    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get selectionHash(): string {
        return this._selectionHash;
    }
    public get counts(): RetryFailedCounts {
        return this._counts;
    }

    public toJSON(): Record<string, unknown> {
        return {
            targetProfile: this._targetProfile,
            selectionHash: this._selectionHash,
            counts: this._counts
        };
    }

    public with(overrides: {targetProfile?: string; selectionHash?: string; counts?: RetryFailedCounts}): RetryFailedPlan {
        return new RetryFailedPlan(
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'selectionHash' in overrides ? overrides.selectionHash! : this._selectionHash,
            'counts' in overrides ? overrides.counts! : this._counts
        );
    }

    public static fromPlain(obj: {targetProfile: string; selectionHash: string; counts: RetryFailedCounts}): RetryFailedPlan {
        return new RetryFailedPlan(
            obj.targetProfile,
            obj.selectionHash,
            obj.counts
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RetryFailedPlan.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RetryFailedPlan.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RetryFailedPlan'
    public baboonTypeIdentifier() {
        return RetryFailedPlan.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return RetryFailedPlan.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return RetryFailedPlan.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return RetryFailedPlan.BaboonMinReaderVersions
    }
    public static jsonCodec(): RetryFailedPlan_JsonCodec {
        return RetryFailedPlan_JsonCodec.instance
    }
    public static binCodec(): RetryFailedPlan_UEBACodec {
        return RetryFailedPlan_UEBACodec.instance
    }
}

export class RetryFailedPlan_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RetryFailedPlan): unknown {
        if (this !== RetryFailedPlan_JsonCodec.lazyInstance.value) {
          return RetryFailedPlan_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "targetProfile": value.targetProfile,
            "selectionHash": value.selectionHash,
            "counts": RetryFailedCounts_JsonCodec.instance.encode(BaboonCodecContext.Default, value.counts),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RetryFailedPlan {
        if (this !== RetryFailedPlan_JsonCodec .lazyInstance.value) {
            return RetryFailedPlan_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RetryFailedPlan (
            obj["targetProfile"] as string,
            obj["selectionHash"] as string,
            RetryFailedCounts_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["counts"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RetryFailedPlan_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RetryFailedPlan_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RetryFailedPlan'
    public baboonTypeIdentifier() {
        return RetryFailedPlan_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetryFailedPlan_JsonCodec())
    public static get instance(): RetryFailedPlan_JsonCodec {
        return RetryFailedPlan_JsonCodec.lazyInstance.value
    }
}

export class RetryFailedPlan_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RetryFailedPlan, writer: BaboonBinWriter): void {
        if (this !== RetryFailedPlan_UEBACodec.lazyInstance.value) {
            RetryFailedPlan_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.selectionHash);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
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
            BinTools.writeString(writer, value.targetProfile);
            BinTools.writeString(writer, value.selectionHash);
            RetryFailedCounts_UEBACodec.instance.encode(ctx, value.counts, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RetryFailedPlan {
        if (this !== RetryFailedPlan_UEBACodec .lazyInstance.value) {
            return RetryFailedPlan_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const targetProfile = BinTools.readString(reader);
        const selectionHash = BinTools.readString(reader);
        const counts = RetryFailedCounts_UEBACodec.instance.decode(ctx, reader);
        return new RetryFailedPlan(
            targetProfile,
            selectionHash,
            counts,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RetryFailedPlan_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RetryFailedPlan_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RetryFailedPlan'
    public baboonTypeIdentifier() {
        return RetryFailedPlan_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetryFailedPlan_UEBACodec())
    public static get instance(): RetryFailedPlan_UEBACodec {
        return RetryFailedPlan_UEBACodec.lazyInstance.value
    }
}