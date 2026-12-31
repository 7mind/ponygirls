import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ActivityCollector, ActivityCollector_JsonCodec, ActivityCollector_UEBACodec} from './ActivityCollector.js'
import {JobCounts, JobCounts_JsonCodec, JobCounts_UEBACodec} from './JobCounts.js'
import {UserInfo, UserInfo_JsonCodec, UserInfo_UEBACodec} from './UserInfo.js'

export class ActivityResult implements BaboonGeneratedLatest {
    private readonly _observedAt: string;
    private readonly _user: UserInfo;
    private readonly _archiveHeads: bigint;
    private readonly _headsWithoutTargetJob: bigint;
    private readonly _current: JobCounts;
    private readonly _historical: JobCounts;
    private readonly _collectors: Array<ActivityCollector>;
    private readonly _totalCollectors: bigint;
    private readonly _allCollectors: bigint;
    private readonly _nextCursor: string | undefined;

    constructor(observedAt: string, user: UserInfo, archiveHeads: bigint, headsWithoutTargetJob: bigint, current: JobCounts, historical: JobCounts, collectors: Array<ActivityCollector>, totalCollectors: bigint, allCollectors: bigint, nextCursor: string | undefined) {
        this._observedAt = observedAt
        this._user = user
        this._archiveHeads = archiveHeads
        this._headsWithoutTargetJob = headsWithoutTargetJob
        this._current = current
        this._historical = historical
        this._collectors = collectors
        this._totalCollectors = totalCollectors
        this._allCollectors = allCollectors
        this._nextCursor = nextCursor
    }

    public get observedAt(): string {
        return this._observedAt;
    }
    public get user(): UserInfo {
        return this._user;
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
    public get collectors(): Array<ActivityCollector> {
        return this._collectors;
    }
    public get totalCollectors(): bigint {
        return this._totalCollectors;
    }
    public get allCollectors(): bigint {
        return this._allCollectors;
    }
    public get nextCursor(): string | undefined {
        return this._nextCursor;
    }

    public toJSON(): Record<string, unknown> {
        return {
            observedAt: this._observedAt,
            user: this._user,
            archiveHeads: this._archiveHeads,
            headsWithoutTargetJob: this._headsWithoutTargetJob,
            current: this._current,
            historical: this._historical,
            collectors: this._collectors,
            totalCollectors: this._totalCollectors,
            allCollectors: this._allCollectors,
            nextCursor: this._nextCursor !== undefined ? this._nextCursor : undefined
        };
    }

    public with(overrides: {observedAt?: string; user?: UserInfo; archiveHeads?: bigint; headsWithoutTargetJob?: bigint; current?: JobCounts; historical?: JobCounts; collectors?: Array<ActivityCollector>; totalCollectors?: bigint; allCollectors?: bigint; nextCursor?: string | undefined}): ActivityResult {
        return new ActivityResult(
            'observedAt' in overrides ? overrides.observedAt! : this._observedAt,
            'user' in overrides ? overrides.user! : this._user,
            'archiveHeads' in overrides ? overrides.archiveHeads! : this._archiveHeads,
            'headsWithoutTargetJob' in overrides ? overrides.headsWithoutTargetJob! : this._headsWithoutTargetJob,
            'current' in overrides ? overrides.current! : this._current,
            'historical' in overrides ? overrides.historical! : this._historical,
            'collectors' in overrides ? overrides.collectors! : this._collectors,
            'totalCollectors' in overrides ? overrides.totalCollectors! : this._totalCollectors,
            'allCollectors' in overrides ? overrides.allCollectors! : this._allCollectors,
            'nextCursor' in overrides ? overrides.nextCursor! : this._nextCursor
        );
    }

    public static fromPlain(obj: {observedAt: string; user: UserInfo; archiveHeads: bigint; headsWithoutTargetJob: bigint; current: JobCounts; historical: JobCounts; collectors: Array<ActivityCollector>; totalCollectors: bigint; allCollectors: bigint; nextCursor: string | undefined}): ActivityResult {
        return new ActivityResult(
            obj.observedAt,
            obj.user,
            obj.archiveHeads,
            obj.headsWithoutTargetJob,
            obj.current,
            obj.historical,
            obj.collectors,
            obj.totalCollectors,
            obj.allCollectors,
            obj.nextCursor
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityResult'
    public baboonTypeIdentifier() {
        return ActivityResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ActivityResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ActivityResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ActivityResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ActivityResult_JsonCodec {
        return ActivityResult_JsonCodec.instance
    }
    public static binCodec(): ActivityResult_UEBACodec {
        return ActivityResult_UEBACodec.instance
    }
}

export class ActivityResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityResult): unknown {
        if (this !== ActivityResult_JsonCodec.lazyInstance.value) {
          return ActivityResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "observedAt": value.observedAt,
            "user": UserInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.user),
            "archiveHeads": value.archiveHeads.toString(),
            "headsWithoutTargetJob": value.headsWithoutTargetJob.toString(),
            "current": JobCounts_JsonCodec.instance.encode(BaboonCodecContext.Default, value.current),
            "historical": JobCounts_JsonCodec.instance.encode(BaboonCodecContext.Default, value.historical),
            "collectors": Array.from(value.collectors).map(item => ActivityCollector_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "totalCollectors": value.totalCollectors.toString(),
            "allCollectors": value.allCollectors.toString(),
            "nextCursor": value.nextCursor === undefined ? null : value.nextCursor,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityResult {
        if (this !== ActivityResult_JsonCodec .lazyInstance.value) {
            return ActivityResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ActivityResult (
            obj["observedAt"] as string,
            UserInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["user"]),
            BaboonJsonDecode.i64(obj["archiveHeads"]),
            BaboonJsonDecode.i64(obj["headsWithoutTargetJob"]),
            JobCounts_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["current"]),
            JobCounts_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["historical"]),
            (obj["collectors"] as unknown[]).map(item => ActivityCollector_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i64(obj["totalCollectors"]),
            BaboonJsonDecode.i64(obj["allCollectors"]),
            obj["nextCursor"] === undefined || obj["nextCursor"] === null ? undefined : obj["nextCursor"] === undefined || obj["nextCursor"] === null ? undefined : obj["nextCursor"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityResult'
    public baboonTypeIdentifier() {
        return ActivityResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityResult_JsonCodec())
    public static get instance(): ActivityResult_JsonCodec {
        return ActivityResult_JsonCodec.lazyInstance.value
    }
}

export class ActivityResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityResult, writer: BaboonBinWriter): void {
        if (this !== ActivityResult_UEBACodec.lazyInstance.value) {
            ActivityResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                UserInfo_UEBACodec.instance.encode(ctx, value.user, buffer);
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.collectors).length);
            for (const item of value.collectors) {
                ActivityCollector_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.totalCollectors);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.allCollectors);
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
            UserInfo_UEBACodec.instance.encode(ctx, value.user, writer);
            BinTools.writeI64(writer, value.archiveHeads);
            BinTools.writeI64(writer, value.headsWithoutTargetJob);
            JobCounts_UEBACodec.instance.encode(ctx, value.current, writer);
            JobCounts_UEBACodec.instance.encode(ctx, value.historical, writer);
            BinTools.writeI32(writer, Array.from(value.collectors).length);
            for (const item of value.collectors) {
                ActivityCollector_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI64(writer, value.totalCollectors);
            BinTools.writeI64(writer, value.allCollectors);
            if (value.nextCursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.nextCursor);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityResult {
        if (this !== ActivityResult_UEBACodec .lazyInstance.value) {
            return ActivityResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const observedAt = BinTools.readString(reader);
        const user = UserInfo_UEBACodec.instance.decode(ctx, reader);
        const archiveHeads = BinTools.readI64(reader);
        const headsWithoutTargetJob = BinTools.readI64(reader);
        const current = JobCounts_UEBACodec.instance.decode(ctx, reader);
        const historical = JobCounts_UEBACodec.instance.decode(ctx, reader);
        const collectors = Array.from({ length: BinTools.readCount(reader) }, () => ActivityCollector_UEBACodec.instance.decode(ctx, reader));
        const totalCollectors = BinTools.readI64(reader);
        const allCollectors = BinTools.readI64(reader);
        const nextCursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new ActivityResult(
            observedAt,
            user,
            archiveHeads,
            headsWithoutTargetJob,
            current,
            historical,
            collectors,
            totalCollectors,
            allCollectors,
            nextCursor,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityResult'
    public baboonTypeIdentifier() {
        return ActivityResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityResult_UEBACodec())
    public static get instance(): ActivityResult_UEBACodec {
        return ActivityResult_UEBACodec.lazyInstance.value
    }
}