import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ActivityJob, ActivityJob_JsonCodec, ActivityJob_UEBACodec} from './ActivityJob.js'

export class ActivityJobsResult implements BaboonGeneratedLatest {
    private readonly _observedAt: string;
    private readonly _jobs: Array<ActivityJob>;
    private readonly _total: bigint;
    private readonly _nextCursor: string | undefined;

    constructor(observedAt: string, jobs: Array<ActivityJob>, total: bigint, nextCursor: string | undefined) {
        this._observedAt = observedAt
        this._jobs = jobs
        this._total = total
        this._nextCursor = nextCursor
    }

    public get observedAt(): string {
        return this._observedAt;
    }
    public get jobs(): Array<ActivityJob> {
        return this._jobs;
    }
    public get total(): bigint {
        return this._total;
    }
    public get nextCursor(): string | undefined {
        return this._nextCursor;
    }

    public toJSON(): Record<string, unknown> {
        return {
            observedAt: this._observedAt,
            jobs: this._jobs,
            total: this._total,
            nextCursor: this._nextCursor !== undefined ? this._nextCursor : undefined
        };
    }

    public with(overrides: {observedAt?: string; jobs?: Array<ActivityJob>; total?: bigint; nextCursor?: string | undefined}): ActivityJobsResult {
        return new ActivityJobsResult(
            'observedAt' in overrides ? overrides.observedAt! : this._observedAt,
            'jobs' in overrides ? overrides.jobs! : this._jobs,
            'total' in overrides ? overrides.total! : this._total,
            'nextCursor' in overrides ? overrides.nextCursor! : this._nextCursor
        );
    }

    public static fromPlain(obj: {observedAt: string; jobs: Array<ActivityJob>; total: bigint; nextCursor: string | undefined}): ActivityJobsResult {
        return new ActivityJobsResult(
            obj.observedAt,
            obj.jobs,
            obj.total,
            obj.nextCursor
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobsResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobsResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobsResult'
    public baboonTypeIdentifier() {
        return ActivityJobsResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ActivityJobsResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ActivityJobsResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ActivityJobsResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ActivityJobsResult_JsonCodec {
        return ActivityJobsResult_JsonCodec.instance
    }
    public static binCodec(): ActivityJobsResult_UEBACodec {
        return ActivityJobsResult_UEBACodec.instance
    }
}

export class ActivityJobsResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobsResult): unknown {
        if (this !== ActivityJobsResult_JsonCodec.lazyInstance.value) {
          return ActivityJobsResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "observedAt": value.observedAt,
            "jobs": Array.from(value.jobs).map(item => ActivityJob_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "total": value.total.toString(),
            "nextCursor": value.nextCursor === undefined ? null : value.nextCursor,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityJobsResult {
        if (this !== ActivityJobsResult_JsonCodec .lazyInstance.value) {
            return ActivityJobsResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ActivityJobsResult (
            obj["observedAt"] as string,
            (obj["jobs"] as unknown[]).map(item => ActivityJob_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i64(obj["total"]),
            obj["nextCursor"] === undefined || obj["nextCursor"] === null ? undefined : obj["nextCursor"] === undefined || obj["nextCursor"] === null ? undefined : obj["nextCursor"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobsResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobsResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobsResult'
    public baboonTypeIdentifier() {
        return ActivityJobsResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobsResult_JsonCodec())
    public static get instance(): ActivityJobsResult_JsonCodec {
        return ActivityJobsResult_JsonCodec.lazyInstance.value
    }
}

export class ActivityJobsResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobsResult, writer: BaboonBinWriter): void {
        if (this !== ActivityJobsResult_UEBACodec.lazyInstance.value) {
            ActivityJobsResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.observedAt);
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
                BinTools.writeI32(buffer, Array.from(value.jobs).length);
            for (const item of value.jobs) {
                ActivityJob_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.total);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.nextCursor === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.nextCursor);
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
            BinTools.writeString(writer, value.observedAt);
            BinTools.writeI32(writer, Array.from(value.jobs).length);
            for (const item of value.jobs) {
                ActivityJob_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI64(writer, value.total);
            if (value.nextCursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.nextCursor);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityJobsResult {
        if (this !== ActivityJobsResult_UEBACodec .lazyInstance.value) {
            return ActivityJobsResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const observedAt = BinTools.readString(reader);
        const jobs = Array.from({ length: BinTools.readCount(reader) }, () => ActivityJob_UEBACodec.instance.decode(ctx, reader));
        const total = BinTools.readI64(reader);
        const nextCursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new ActivityJobsResult(
            observedAt,
            jobs,
            total,
            nextCursor,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobsResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobsResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobsResult'
    public baboonTypeIdentifier() {
        return ActivityJobsResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobsResult_UEBACodec())
    public static get instance(): ActivityJobsResult_UEBACodec {
        return ActivityJobsResult_UEBACodec.lazyInstance.value
    }
}