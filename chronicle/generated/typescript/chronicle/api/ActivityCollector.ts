import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CollectorStatus, CollectorStatus_JsonCodec, CollectorStatus_UEBACodec} from './CollectorStatus.js'
import {JobCounts, JobCounts_JsonCodec, JobCounts_UEBACodec} from './JobCounts.js'

export class ActivityCollector implements BaboonGeneratedLatest {
    private readonly _collectorId: string;
    private readonly _status: CollectorStatus | undefined;
    private readonly _archiveHeads: bigint;
    private readonly _headsWithoutTargetJob: bigint;
    private readonly _current: JobCounts;
    private readonly _historical: JobCounts;

    constructor(collectorId: string, status: CollectorStatus | undefined, archiveHeads: bigint, headsWithoutTargetJob: bigint, current: JobCounts, historical: JobCounts) {
        this._collectorId = collectorId
        this._status = status
        this._archiveHeads = archiveHeads
        this._headsWithoutTargetJob = headsWithoutTargetJob
        this._current = current
        this._historical = historical
    }

    public get collectorId(): string {
        return this._collectorId;
    }
    public get status(): CollectorStatus | undefined {
        return this._status;
    }
    public get archiveHeads(): bigint {
        return this._archiveHeads;
    }
    public get headsWithoutTargetJob(): bigint {
        return this._headsWithoutTargetJob;
    }
    public get current(): JobCounts {
        return this._current;
    }
    public get historical(): JobCounts {
        return this._historical;
    }

    public toJSON(): Record<string, unknown> {
        return {
            collectorId: this._collectorId,
            status: this._status !== undefined ? this._status : undefined,
            archiveHeads: this._archiveHeads,
            headsWithoutTargetJob: this._headsWithoutTargetJob,
            current: this._current,
            historical: this._historical
        };
    }

    public with(overrides: {collectorId?: string; status?: CollectorStatus | undefined; archiveHeads?: bigint; headsWithoutTargetJob?: bigint; current?: JobCounts; historical?: JobCounts}): ActivityCollector {
        return new ActivityCollector(
            'collectorId' in overrides ? overrides.collectorId! : this._collectorId,
            'status' in overrides ? overrides.status! : this._status,
            'archiveHeads' in overrides ? overrides.archiveHeads! : this._archiveHeads,
            'headsWithoutTargetJob' in overrides ? overrides.headsWithoutTargetJob! : this._headsWithoutTargetJob,
            'current' in overrides ? overrides.current! : this._current,
            'historical' in overrides ? overrides.historical! : this._historical
        );
    }

    public static fromPlain(obj: {collectorId: string; status: CollectorStatus | undefined; archiveHeads: bigint; headsWithoutTargetJob: bigint; current: JobCounts; historical: JobCounts}): ActivityCollector {
        return new ActivityCollector(
            obj.collectorId,
            obj.status,
            obj.archiveHeads,
            obj.headsWithoutTargetJob,
            obj.current,
            obj.historical
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityCollector.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityCollector.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityCollector'
    public baboonTypeIdentifier() {
        return ActivityCollector.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ActivityCollector.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ActivityCollector.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ActivityCollector.BaboonMinReaderVersions
    }
    public static jsonCodec(): ActivityCollector_JsonCodec {
        return ActivityCollector_JsonCodec.instance
    }
    public static binCodec(): ActivityCollector_UEBACodec {
        return ActivityCollector_UEBACodec.instance
    }
}

export class ActivityCollector_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityCollector): unknown {
        if (this !== ActivityCollector_JsonCodec.lazyInstance.value) {
          return ActivityCollector_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "collectorId": value.collectorId,
            "status": value.status === undefined ? null : CollectorStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, value.status),
            "archiveHeads": value.archiveHeads.toString(),
            "headsWithoutTargetJob": value.headsWithoutTargetJob.toString(),
            "current": JobCounts_JsonCodec.instance.encode(BaboonCodecContext.Default, value.current),
            "historical": JobCounts_JsonCodec.instance.encode(BaboonCodecContext.Default, value.historical),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityCollector {
        if (this !== ActivityCollector_JsonCodec .lazyInstance.value) {
            return ActivityCollector_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ActivityCollector (
            obj["collectorId"] as string,
            obj["status"] === undefined || obj["status"] === null ? undefined : obj["status"] === undefined || obj["status"] === null ? undefined : CollectorStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["status"]),
            BaboonJsonDecode.i64(obj["archiveHeads"]),
            BaboonJsonDecode.i64(obj["headsWithoutTargetJob"]),
            JobCounts_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["current"]),
            JobCounts_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["historical"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityCollector_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityCollector_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityCollector'
    public baboonTypeIdentifier() {
        return ActivityCollector_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityCollector_JsonCodec())
    public static get instance(): ActivityCollector_JsonCodec {
        return ActivityCollector_JsonCodec.lazyInstance.value
    }
}

export class ActivityCollector_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityCollector, writer: BaboonBinWriter): void {
        if (this !== ActivityCollector_UEBACodec.lazyInstance.value) {
            ActivityCollector_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.collectorId);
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
                if (value.status === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                CollectorStatus_UEBACodec.instance.encode(ctx, value.status, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.archiveHeads);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.headsWithoutTargetJob);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                JobCounts_UEBACodec.instance.encode(ctx, value.current, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 65)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                JobCounts_UEBACodec.instance.encode(ctx, value.historical, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 65)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.collectorId);
            if (value.status === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                CollectorStatus_UEBACodec.instance.encode(ctx, value.status, writer);
            }
            BinTools.writeI64(writer, value.archiveHeads);
            BinTools.writeI64(writer, value.headsWithoutTargetJob);
            JobCounts_UEBACodec.instance.encode(ctx, value.current, writer);
            JobCounts_UEBACodec.instance.encode(ctx, value.historical, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityCollector {
        if (this !== ActivityCollector_UEBACodec .lazyInstance.value) {
            return ActivityCollector_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const collectorId = BinTools.readString(reader);
        const status = (!BinTools.readBool(reader) ? undefined : CollectorStatus_UEBACodec.instance.decode(ctx, reader));
        const archiveHeads = BinTools.readI64(reader);
        const headsWithoutTargetJob = BinTools.readI64(reader);
        const current = JobCounts_UEBACodec.instance.decode(ctx, reader);
        const historical = JobCounts_UEBACodec.instance.decode(ctx, reader);
        return new ActivityCollector(
            collectorId,
            status,
            archiveHeads,
            headsWithoutTargetJob,
            current,
            historical,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityCollector_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityCollector_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityCollector'
    public baboonTypeIdentifier() {
        return ActivityCollector_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityCollector_UEBACodec())
    public static get instance(): ActivityCollector_UEBACodec {
        return ActivityCollector_UEBACodec.lazyInstance.value
    }
}