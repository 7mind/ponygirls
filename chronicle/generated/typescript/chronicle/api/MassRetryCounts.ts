import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RetryFailedCounts, RetryFailedCounts_JsonCodec, RetryFailedCounts_UEBACodec} from './RetryFailedCounts.js'

export class MassRetryCounts implements BaboonGeneratedLatest {
    private readonly _requeued: bigint;
    private readonly _renewed: bigint;
    private readonly _renewedWindows: bigint;
    private readonly _renewedWithoutWindowCount: bigint;
    private readonly _retry: RetryFailedCounts;

    constructor(requeued: bigint, renewed: bigint, renewedWindows: bigint, renewedWithoutWindowCount: bigint, retry: RetryFailedCounts) {
        this._requeued = requeued
        this._renewed = renewed
        this._renewedWindows = renewedWindows
        this._renewedWithoutWindowCount = renewedWithoutWindowCount
        this._retry = retry
    }

    public get requeued(): bigint {
        return this._requeued;
    }
    public get renewed(): bigint {
        return this._renewed;
    }
    public get renewedWindows(): bigint {
        return this._renewedWindows;
    }
    public get renewedWithoutWindowCount(): bigint {
        return this._renewedWithoutWindowCount;
    }
    public get retry(): RetryFailedCounts {
        return this._retry;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requeued: this._requeued,
            renewed: this._renewed,
            renewedWindows: this._renewedWindows,
            renewedWithoutWindowCount: this._renewedWithoutWindowCount,
            retry: this._retry
        };
    }

    public with(overrides: {requeued?: bigint; renewed?: bigint; renewedWindows?: bigint; renewedWithoutWindowCount?: bigint; retry?: RetryFailedCounts}): MassRetryCounts {
        return new MassRetryCounts(
            'requeued' in overrides ? overrides.requeued! : this._requeued,
            'renewed' in overrides ? overrides.renewed! : this._renewed,
            'renewedWindows' in overrides ? overrides.renewedWindows! : this._renewedWindows,
            'renewedWithoutWindowCount' in overrides ? overrides.renewedWithoutWindowCount! : this._renewedWithoutWindowCount,
            'retry' in overrides ? overrides.retry! : this._retry
        );
    }

    public static fromPlain(obj: {requeued: bigint; renewed: bigint; renewedWindows: bigint; renewedWithoutWindowCount: bigint; retry: RetryFailedCounts}): MassRetryCounts {
        return new MassRetryCounts(
            obj.requeued,
            obj.renewed,
            obj.renewedWindows,
            obj.renewedWithoutWindowCount,
            obj.retry
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MassRetryCounts.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MassRetryCounts.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MassRetryCounts'
    public baboonTypeIdentifier() {
        return MassRetryCounts.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return MassRetryCounts.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return MassRetryCounts.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return MassRetryCounts.BaboonMinReaderVersions
    }
    public static jsonCodec(): MassRetryCounts_JsonCodec {
        return MassRetryCounts_JsonCodec.instance
    }
    public static binCodec(): MassRetryCounts_UEBACodec {
        return MassRetryCounts_UEBACodec.instance
    }
}

export class MassRetryCounts_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MassRetryCounts): unknown {
        if (this !== MassRetryCounts_JsonCodec.lazyInstance.value) {
          return MassRetryCounts_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requeued": value.requeued.toString(),
            "renewed": value.renewed.toString(),
            "renewedWindows": value.renewedWindows.toString(),
            "renewedWithoutWindowCount": value.renewedWithoutWindowCount.toString(),
            "retry": RetryFailedCounts_JsonCodec.instance.encode(BaboonCodecContext.Default, value.retry),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MassRetryCounts {
        if (this !== MassRetryCounts_JsonCodec .lazyInstance.value) {
            return MassRetryCounts_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new MassRetryCounts (
            BaboonJsonDecode.i64(obj["requeued"]),
            BaboonJsonDecode.i64(obj["renewed"]),
            BaboonJsonDecode.i64(obj["renewedWindows"]),
            BaboonJsonDecode.i64(obj["renewedWithoutWindowCount"]),
            RetryFailedCounts_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["retry"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MassRetryCounts_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MassRetryCounts_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MassRetryCounts'
    public baboonTypeIdentifier() {
        return MassRetryCounts_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MassRetryCounts_JsonCodec())
    public static get instance(): MassRetryCounts_JsonCodec {
        return MassRetryCounts_JsonCodec.lazyInstance.value
    }
}

export class MassRetryCounts_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: MassRetryCounts, writer: BaboonBinWriter): void {
        if (this !== MassRetryCounts_UEBACodec.lazyInstance.value) {
            MassRetryCounts_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.requeued);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.renewed);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.renewedWindows);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.renewedWithoutWindowCount);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                RetryFailedCounts_UEBACodec.instance.encode(ctx, value.retry, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 57)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.requeued);
            BinTools.writeI64(writer, value.renewed);
            BinTools.writeI64(writer, value.renewedWindows);
            BinTools.writeI64(writer, value.renewedWithoutWindowCount);
            RetryFailedCounts_UEBACodec.instance.encode(ctx, value.retry, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): MassRetryCounts {
        if (this !== MassRetryCounts_UEBACodec .lazyInstance.value) {
            return MassRetryCounts_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requeued = BinTools.readI64(reader);
        const renewed = BinTools.readI64(reader);
        const renewedWindows = BinTools.readI64(reader);
        const renewedWithoutWindowCount = BinTools.readI64(reader);
        const retry = RetryFailedCounts_UEBACodec.instance.decode(ctx, reader);
        return new MassRetryCounts(
            requeued,
            renewed,
            renewedWindows,
            renewedWithoutWindowCount,
            retry,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MassRetryCounts_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MassRetryCounts_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MassRetryCounts'
    public baboonTypeIdentifier() {
        return MassRetryCounts_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MassRetryCounts_UEBACodec())
    public static get instance(): MassRetryCounts_UEBACodec {
        return MassRetryCounts_UEBACodec.lazyInstance.value
    }
}