import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class IndexingSessions implements BaboonGeneratedLatest {
    private readonly _total: bigint;
    private readonly _indexedCurrent: bigint;
    private readonly _olderProfile: bigint;
    private readonly _awaiting: bigint;
    private readonly _queued: bigint;
    private readonly _running: bigint;
    private readonly _failed: bigint;
    private readonly _orphaned: bigint;

    constructor(total: bigint, indexedCurrent: bigint, olderProfile: bigint, awaiting: bigint, queued: bigint, running: bigint, failed: bigint, orphaned: bigint) {
        this._total = total
        this._indexedCurrent = indexedCurrent
        this._olderProfile = olderProfile
        this._awaiting = awaiting
        this._queued = queued
        this._running = running
        this._failed = failed
        this._orphaned = orphaned
    }

    public get total(): bigint {
        return this._total;
    }
    public get indexedCurrent(): bigint {
        return this._indexedCurrent;
    }
    public get olderProfile(): bigint {
        return this._olderProfile;
    }
    public get awaiting(): bigint {
        return this._awaiting;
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
    public get orphaned(): bigint {
        return this._orphaned;
    }

    public toJSON(): Record<string, unknown> {
        return {
            total: this._total,
            indexedCurrent: this._indexedCurrent,
            olderProfile: this._olderProfile,
            awaiting: this._awaiting,
            queued: this._queued,
            running: this._running,
            failed: this._failed,
            orphaned: this._orphaned
        };
    }

    public with(overrides: {total?: bigint; indexedCurrent?: bigint; olderProfile?: bigint; awaiting?: bigint; queued?: bigint; running?: bigint; failed?: bigint; orphaned?: bigint}): IndexingSessions {
        return new IndexingSessions(
            'total' in overrides ? overrides.total! : this._total,
            'indexedCurrent' in overrides ? overrides.indexedCurrent! : this._indexedCurrent,
            'olderProfile' in overrides ? overrides.olderProfile! : this._olderProfile,
            'awaiting' in overrides ? overrides.awaiting! : this._awaiting,
            'queued' in overrides ? overrides.queued! : this._queued,
            'running' in overrides ? overrides.running! : this._running,
            'failed' in overrides ? overrides.failed! : this._failed,
            'orphaned' in overrides ? overrides.orphaned! : this._orphaned
        );
    }

    public static fromPlain(obj: {total: bigint; indexedCurrent: bigint; olderProfile: bigint; awaiting: bigint; queued: bigint; running: bigint; failed: bigint; orphaned: bigint}): IndexingSessions {
        return new IndexingSessions(
            obj.total,
            obj.indexedCurrent,
            obj.olderProfile,
            obj.awaiting,
            obj.queued,
            obj.running,
            obj.failed,
            obj.orphaned
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingSessions.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingSessions.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingSessions'
    public baboonTypeIdentifier() {
        return IndexingSessions.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IndexingSessions.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IndexingSessions.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IndexingSessions.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingSessions_JsonCodec {
        return IndexingSessions_JsonCodec.instance
    }
    public static binCodec(): IndexingSessions_UEBACodec {
        return IndexingSessions_UEBACodec.instance
    }
}

export class IndexingSessions_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingSessions): unknown {
        if (this !== IndexingSessions_JsonCodec.lazyInstance.value) {
          return IndexingSessions_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "total": value.total.toString(),
            "indexedCurrent": value.indexedCurrent.toString(),
            "olderProfile": value.olderProfile.toString(),
            "awaiting": value.awaiting.toString(),
            "queued": value.queued.toString(),
            "running": value.running.toString(),
            "failed": value.failed.toString(),
            "orphaned": value.orphaned.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingSessions {
        if (this !== IndexingSessions_JsonCodec .lazyInstance.value) {
            return IndexingSessions_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingSessions (
            BaboonJsonDecode.i64(obj["total"]),
            BaboonJsonDecode.i64(obj["indexedCurrent"]),
            BaboonJsonDecode.i64(obj["olderProfile"]),
            BaboonJsonDecode.i64(obj["awaiting"]),
            BaboonJsonDecode.i64(obj["queued"]),
            BaboonJsonDecode.i64(obj["running"]),
            BaboonJsonDecode.i64(obj["failed"]),
            BaboonJsonDecode.i64(obj["orphaned"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingSessions_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingSessions_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingSessions'
    public baboonTypeIdentifier() {
        return IndexingSessions_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingSessions_JsonCodec())
    public static get instance(): IndexingSessions_JsonCodec {
        return IndexingSessions_JsonCodec.lazyInstance.value
    }
}

export class IndexingSessions_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingSessions, writer: BaboonBinWriter): void {
        if (this !== IndexingSessions_UEBACodec.lazyInstance.value) {
            IndexingSessions_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI64(buffer, value.indexedCurrent);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.olderProfile);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.awaiting);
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
                
                BinTools.writeI64(buffer, value.orphaned);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.total);
            BinTools.writeI64(writer, value.indexedCurrent);
            BinTools.writeI64(writer, value.olderProfile);
            BinTools.writeI64(writer, value.awaiting);
            BinTools.writeI64(writer, value.queued);
            BinTools.writeI64(writer, value.running);
            BinTools.writeI64(writer, value.failed);
            BinTools.writeI64(writer, value.orphaned);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingSessions {
        if (this !== IndexingSessions_UEBACodec .lazyInstance.value) {
            return IndexingSessions_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const total = BinTools.readI64(reader);
        const indexedCurrent = BinTools.readI64(reader);
        const olderProfile = BinTools.readI64(reader);
        const awaiting = BinTools.readI64(reader);
        const queued = BinTools.readI64(reader);
        const running = BinTools.readI64(reader);
        const failed = BinTools.readI64(reader);
        const orphaned = BinTools.readI64(reader);
        return new IndexingSessions(
            total,
            indexedCurrent,
            olderProfile,
            awaiting,
            queued,
            running,
            failed,
            orphaned,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingSessions_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingSessions_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingSessions'
    public baboonTypeIdentifier() {
        return IndexingSessions_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingSessions_UEBACodec())
    public static get instance(): IndexingSessions_UEBACodec {
        return IndexingSessions_UEBACodec.lazyInstance.value
    }
}