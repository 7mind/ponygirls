import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class JobCounts implements BaboonGeneratedLatest {
    private readonly _total: bigint;
    private readonly _queued: bigint;
    private readonly _running: bigint;
    private readonly _failed: bigint;
    private readonly _complete: bigint;
    private readonly _activeRunning: bigint;
    private readonly _expiredRunning: bigint;
    private readonly _unleasedRunning: bigint;

    constructor(total: bigint, queued: bigint, running: bigint, failed: bigint, complete: bigint, activeRunning: bigint, expiredRunning: bigint, unleasedRunning: bigint) {
        this._total = total
        this._queued = queued
        this._running = running
        this._failed = failed
        this._complete = complete
        this._activeRunning = activeRunning
        this._expiredRunning = expiredRunning
        this._unleasedRunning = unleasedRunning
    }

    public get total(): bigint {
        return this._total;
    }
    public get queued(): bigint {
        return this._queued;
    }
    public get running(): bigint {
        return this._running;
    }
    public get failed(): bigint {
        return this._failed;
    }
    public get complete(): bigint {
        return this._complete;
    }
    public get activeRunning(): bigint {
        return this._activeRunning;
    }
    public get expiredRunning(): bigint {
        return this._expiredRunning;
    }
    public get unleasedRunning(): bigint {
        return this._unleasedRunning;
    }

    public toJSON(): Record<string, unknown> {
        return {
            total: this._total,
            queued: this._queued,
            running: this._running,
            failed: this._failed,
            complete: this._complete,
            activeRunning: this._activeRunning,
            expiredRunning: this._expiredRunning,
            unleasedRunning: this._unleasedRunning
        };
    }

    public with(overrides: {total?: bigint; queued?: bigint; running?: bigint; failed?: bigint; complete?: bigint; activeRunning?: bigint; expiredRunning?: bigint; unleasedRunning?: bigint}): JobCounts {
        return new JobCounts(
            'total' in overrides ? overrides.total! : this._total,
            'queued' in overrides ? overrides.queued! : this._queued,
            'running' in overrides ? overrides.running! : this._running,
            'failed' in overrides ? overrides.failed! : this._failed,
            'complete' in overrides ? overrides.complete! : this._complete,
            'activeRunning' in overrides ? overrides.activeRunning! : this._activeRunning,
            'expiredRunning' in overrides ? overrides.expiredRunning! : this._expiredRunning,
            'unleasedRunning' in overrides ? overrides.unleasedRunning! : this._unleasedRunning
        );
    }

    public static fromPlain(obj: {total: bigint; queued: bigint; running: bigint; failed: bigint; complete: bigint; activeRunning: bigint; expiredRunning: bigint; unleasedRunning: bigint}): JobCounts {
        return new JobCounts(
            obj.total,
            obj.queued,
            obj.running,
            obj.failed,
            obj.complete,
            obj.activeRunning,
            obj.expiredRunning,
            obj.unleasedRunning
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return JobCounts.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return JobCounts.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#JobCounts'
    public baboonTypeIdentifier() {
        return JobCounts.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return JobCounts.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return JobCounts.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return JobCounts.BaboonMinReaderVersions
    }
    public static jsonCodec(): JobCounts_JsonCodec {
        return JobCounts_JsonCodec.instance
    }
    public static binCodec(): JobCounts_UEBACodec {
        return JobCounts_UEBACodec.instance
    }
}

export class JobCounts_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: JobCounts): unknown {
        if (this !== JobCounts_JsonCodec.lazyInstance.value) {
          return JobCounts_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "total": value.total.toString(),
            "queued": value.queued.toString(),
            "running": value.running.toString(),
            "failed": value.failed.toString(),
            "complete": value.complete.toString(),
            "activeRunning": value.activeRunning.toString(),
            "expiredRunning": value.expiredRunning.toString(),
            "unleasedRunning": value.unleasedRunning.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): JobCounts {
        if (this !== JobCounts_JsonCodec .lazyInstance.value) {
            return JobCounts_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new JobCounts (
            BaboonJsonDecode.i64(obj["total"]),
            BaboonJsonDecode.i64(obj["queued"]),
            BaboonJsonDecode.i64(obj["running"]),
            BaboonJsonDecode.i64(obj["failed"]),
            BaboonJsonDecode.i64(obj["complete"]),
            BaboonJsonDecode.i64(obj["activeRunning"]),
            BaboonJsonDecode.i64(obj["expiredRunning"]),
            BaboonJsonDecode.i64(obj["unleasedRunning"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return JobCounts_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return JobCounts_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#JobCounts'
    public baboonTypeIdentifier() {
        return JobCounts_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JobCounts_JsonCodec())
    public static get instance(): JobCounts_JsonCodec {
        return JobCounts_JsonCodec.lazyInstance.value
    }
}

export class JobCounts_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: JobCounts, writer: BaboonBinWriter): void {
        if (this !== JobCounts_UEBACodec.lazyInstance.value) {
            JobCounts_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.total);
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
                
                BinTools.writeI64(buffer, value.running);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.failed);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.complete);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.activeRunning);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.expiredRunning);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.unleasedRunning);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.total);
            BinTools.writeI64(writer, value.queued);
            BinTools.writeI64(writer, value.running);
            BinTools.writeI64(writer, value.failed);
            BinTools.writeI64(writer, value.complete);
            BinTools.writeI64(writer, value.activeRunning);
            BinTools.writeI64(writer, value.expiredRunning);
            BinTools.writeI64(writer, value.unleasedRunning);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): JobCounts {
        if (this !== JobCounts_UEBACodec .lazyInstance.value) {
            return JobCounts_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const total = BinTools.readI64(reader);
        const queued = BinTools.readI64(reader);
        const running = BinTools.readI64(reader);
        const failed = BinTools.readI64(reader);
        const complete = BinTools.readI64(reader);
        const activeRunning = BinTools.readI64(reader);
        const expiredRunning = BinTools.readI64(reader);
        const unleasedRunning = BinTools.readI64(reader);
        return new JobCounts(
            total,
            queued,
            running,
            failed,
            complete,
            activeRunning,
            expiredRunning,
            unleasedRunning,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return JobCounts_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return JobCounts_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#JobCounts'
    public baboonTypeIdentifier() {
        return JobCounts_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JobCounts_UEBACodec())
    public static get instance(): JobCounts_UEBACodec {
        return JobCounts_UEBACodec.lazyInstance.value
    }
}