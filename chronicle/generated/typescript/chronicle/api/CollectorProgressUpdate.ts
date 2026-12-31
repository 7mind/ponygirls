import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CollectorCounters, CollectorCounters_JsonCodec, CollectorCounters_UEBACodec} from './CollectorCounters.js'
import {CollectorPhase, CollectorPhase_JsonCodec, CollectorPhase_UEBACodec} from './CollectorPhase.js'

export class CollectorProgressUpdate implements BaboonGeneratedLatest {
    private readonly _collectorId: string;
    private readonly _sequence: bigint;
    private readonly _runId: string;
    private readonly _phase: CollectorPhase;
    private readonly _startedAt: string;
    private readonly _counters: CollectorCounters;
    private readonly _totalUploadBytes: bigint;
    private readonly _uploadedBytes: bigint;
    private readonly _currentUploadTotalBytes: bigint | undefined;
    private readonly _error: string | undefined;

    constructor(collectorId: string, sequence: bigint, runId: string, phase: CollectorPhase, startedAt: string, counters: CollectorCounters, totalUploadBytes: bigint, uploadedBytes: bigint, currentUploadTotalBytes: bigint | undefined, error: string | undefined) {
        this._collectorId = collectorId
        this._sequence = sequence
        this._runId = runId
        this._phase = phase
        this._startedAt = startedAt
        this._counters = counters
        this._totalUploadBytes = totalUploadBytes
        this._uploadedBytes = uploadedBytes
        this._currentUploadTotalBytes = currentUploadTotalBytes
        this._error = error
    }

    public get collectorId(): string {
        return this._collectorId;
    }
    public get sequence(): bigint {
        return this._sequence;
    }
    public get runId(): string {
        return this._runId;
    }
    public get phase(): CollectorPhase {
        return this._phase;
    }
    public get startedAt(): string {
        return this._startedAt;
    }
    public get counters(): CollectorCounters {
        return this._counters;
    }
    public get totalUploadBytes(): bigint {
        return this._totalUploadBytes;
    }
    public get uploadedBytes(): bigint {
        return this._uploadedBytes;
    }
    public get currentUploadTotalBytes(): bigint | undefined {
        return this._currentUploadTotalBytes;
    }
    public get error(): string | undefined {
        return this._error;
    }

    public toJSON(): Record<string, unknown> {
        return {
            collectorId: this._collectorId,
            sequence: this._sequence,
            runId: this._runId,
            phase: this._phase,
            startedAt: this._startedAt,
            counters: this._counters,
            totalUploadBytes: this._totalUploadBytes,
            uploadedBytes: this._uploadedBytes,
            currentUploadTotalBytes: this._currentUploadTotalBytes !== undefined ? this._currentUploadTotalBytes : undefined,
            error: this._error !== undefined ? this._error : undefined
        };
    }

    public with(overrides: {collectorId?: string; sequence?: bigint; runId?: string; phase?: CollectorPhase; startedAt?: string; counters?: CollectorCounters; totalUploadBytes?: bigint; uploadedBytes?: bigint; currentUploadTotalBytes?: bigint | undefined; error?: string | undefined}): CollectorProgressUpdate {
        return new CollectorProgressUpdate(
            'collectorId' in overrides ? overrides.collectorId! : this._collectorId,
            'sequence' in overrides ? overrides.sequence! : this._sequence,
            'runId' in overrides ? overrides.runId! : this._runId,
            'phase' in overrides ? overrides.phase! : this._phase,
            'startedAt' in overrides ? overrides.startedAt! : this._startedAt,
            'counters' in overrides ? overrides.counters! : this._counters,
            'totalUploadBytes' in overrides ? overrides.totalUploadBytes! : this._totalUploadBytes,
            'uploadedBytes' in overrides ? overrides.uploadedBytes! : this._uploadedBytes,
            'currentUploadTotalBytes' in overrides ? overrides.currentUploadTotalBytes! : this._currentUploadTotalBytes,
            'error' in overrides ? overrides.error! : this._error
        );
    }

    public static fromPlain(obj: {collectorId: string; sequence: bigint; runId: string; phase: CollectorPhase; startedAt: string; counters: CollectorCounters; totalUploadBytes: bigint; uploadedBytes: bigint; currentUploadTotalBytes: bigint | undefined; error: string | undefined}): CollectorProgressUpdate {
        return new CollectorProgressUpdate(
            obj.collectorId,
            obj.sequence,
            obj.runId,
            obj.phase,
            obj.startedAt,
            obj.counters,
            obj.totalUploadBytes,
            obj.uploadedBytes,
            obj.currentUploadTotalBytes,
            obj.error
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorProgressUpdate.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorProgressUpdate.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorProgressUpdate'
    public baboonTypeIdentifier() {
        return CollectorProgressUpdate.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return CollectorProgressUpdate.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return CollectorProgressUpdate.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return CollectorProgressUpdate.BaboonMinReaderVersions
    }
    public static jsonCodec(): CollectorProgressUpdate_JsonCodec {
        return CollectorProgressUpdate_JsonCodec.instance
    }
    public static binCodec(): CollectorProgressUpdate_UEBACodec {
        return CollectorProgressUpdate_UEBACodec.instance
    }
}

export class CollectorProgressUpdate_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CollectorProgressUpdate): unknown {
        if (this !== CollectorProgressUpdate_JsonCodec.lazyInstance.value) {
          return CollectorProgressUpdate_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "collectorId": value.collectorId,
            "sequence": value.sequence.toString(),
            "runId": value.runId,
            "phase": CollectorPhase_JsonCodec.instance.encode(BaboonCodecContext.Default, value.phase),
            "startedAt": value.startedAt,
            "counters": CollectorCounters_JsonCodec.instance.encode(BaboonCodecContext.Default, value.counters),
            "totalUploadBytes": value.totalUploadBytes.toString(),
            "uploadedBytes": value.uploadedBytes.toString(),
            "currentUploadTotalBytes": value.currentUploadTotalBytes === undefined ? null : value.currentUploadTotalBytes.toString(),
            "error": value.error === undefined ? null : value.error,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CollectorProgressUpdate {
        if (this !== CollectorProgressUpdate_JsonCodec .lazyInstance.value) {
            return CollectorProgressUpdate_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CollectorProgressUpdate (
            obj["collectorId"] as string,
            BaboonJsonDecode.i64(obj["sequence"]),
            obj["runId"] as string,
            CollectorPhase_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["phase"]),
            obj["startedAt"] as string,
            CollectorCounters_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["counters"]),
            BaboonJsonDecode.i64(obj["totalUploadBytes"]),
            BaboonJsonDecode.i64(obj["uploadedBytes"]),
            obj["currentUploadTotalBytes"] === undefined || obj["currentUploadTotalBytes"] === null ? undefined : obj["currentUploadTotalBytes"] === undefined || obj["currentUploadTotalBytes"] === null ? undefined : BaboonJsonDecode.i64(obj["currentUploadTotalBytes"]),
            obj["error"] === undefined || obj["error"] === null ? undefined : obj["error"] === undefined || obj["error"] === null ? undefined : obj["error"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorProgressUpdate_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorProgressUpdate_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorProgressUpdate'
    public baboonTypeIdentifier() {
        return CollectorProgressUpdate_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CollectorProgressUpdate_JsonCodec())
    public static get instance(): CollectorProgressUpdate_JsonCodec {
        return CollectorProgressUpdate_JsonCodec.lazyInstance.value
    }
}

export class CollectorProgressUpdate_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CollectorProgressUpdate, writer: BaboonBinWriter): void {
        if (this !== CollectorProgressUpdate_UEBACodec.lazyInstance.value) {
            CollectorProgressUpdate_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI64(buffer, value.sequence);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.runId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                CollectorPhase_UEBACodec.instance.encode(ctx, value.phase, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.startedAt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                CollectorCounters_UEBACodec.instance.encode(ctx, value.counters, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 57)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.totalUploadBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.uploadedBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.currentUploadTotalBytes === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.currentUploadTotalBytes);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.error === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.error);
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
            BinTools.writeString(writer, value.collectorId);
            BinTools.writeI64(writer, value.sequence);
            BinTools.writeUuid(writer, value.runId);
            CollectorPhase_UEBACodec.instance.encode(ctx, value.phase, writer);
            BinTools.writeString(writer, value.startedAt);
            CollectorCounters_UEBACodec.instance.encode(ctx, value.counters, writer);
            BinTools.writeI64(writer, value.totalUploadBytes);
            BinTools.writeI64(writer, value.uploadedBytes);
            if (value.currentUploadTotalBytes === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.currentUploadTotalBytes);
            }
            if (value.error === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.error);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CollectorProgressUpdate {
        if (this !== CollectorProgressUpdate_UEBACodec .lazyInstance.value) {
            return CollectorProgressUpdate_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const collectorId = BinTools.readString(reader);
        const sequence = BinTools.readI64(reader);
        const runId = BinTools.readUuid(reader);
        const phase = CollectorPhase_UEBACodec.instance.decode(ctx, reader);
        const startedAt = BinTools.readString(reader);
        const counters = CollectorCounters_UEBACodec.instance.decode(ctx, reader);
        const totalUploadBytes = BinTools.readI64(reader);
        const uploadedBytes = BinTools.readI64(reader);
        const currentUploadTotalBytes = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const error = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new CollectorProgressUpdate(
            collectorId,
            sequence,
            runId,
            phase,
            startedAt,
            counters,
            totalUploadBytes,
            uploadedBytes,
            currentUploadTotalBytes,
            error,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorProgressUpdate_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorProgressUpdate_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorProgressUpdate'
    public baboonTypeIdentifier() {
        return CollectorProgressUpdate_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CollectorProgressUpdate_UEBACodec())
    public static get instance(): CollectorProgressUpdate_UEBACodec {
        return CollectorProgressUpdate_UEBACodec.lazyInstance.value
    }
}