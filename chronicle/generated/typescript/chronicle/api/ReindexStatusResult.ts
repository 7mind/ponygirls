import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ReindexStatusResult implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _targetProfile: string;
    private readonly _total: bigint;
    private readonly _complete: bigint;
    private readonly _superseded: bigint;
    private readonly _failed: bigint;
    private readonly _pending: bigint;

    constructor(requestId: string, targetProfile: string, total: bigint, complete: bigint, superseded: bigint, failed: bigint, pending: bigint) {
        this._requestId = requestId
        this._targetProfile = targetProfile
        this._total = total
        this._complete = complete
        this._superseded = superseded
        this._failed = failed
        this._pending = pending
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get total(): bigint {
        return this._total;
    }
    public get complete(): bigint {
        return this._complete;
    }
    public get superseded(): bigint {
        return this._superseded;
    }
    public get failed(): bigint {
        return this._failed;
    }
    public get pending(): bigint {
        return this._pending;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            targetProfile: this._targetProfile,
            total: this._total,
            complete: this._complete,
            superseded: this._superseded,
            failed: this._failed,
            pending: this._pending
        };
    }

    public with(overrides: {requestId?: string; targetProfile?: string; total?: bigint; complete?: bigint; superseded?: bigint; failed?: bigint; pending?: bigint}): ReindexStatusResult {
        return new ReindexStatusResult(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'total' in overrides ? overrides.total! : this._total,
            'complete' in overrides ? overrides.complete! : this._complete,
            'superseded' in overrides ? overrides.superseded! : this._superseded,
            'failed' in overrides ? overrides.failed! : this._failed,
            'pending' in overrides ? overrides.pending! : this._pending
        );
    }

    public static fromPlain(obj: {requestId: string; targetProfile: string; total: bigint; complete: bigint; superseded: bigint; failed: bigint; pending: bigint}): ReindexStatusResult {
        return new ReindexStatusResult(
            obj.requestId,
            obj.targetProfile,
            obj.total,
            obj.complete,
            obj.superseded,
            obj.failed,
            obj.pending
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ReindexStatusResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ReindexStatusResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ReindexStatusResult'
    public baboonTypeIdentifier() {
        return ReindexStatusResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ReindexStatusResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ReindexStatusResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ReindexStatusResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ReindexStatusResult_JsonCodec {
        return ReindexStatusResult_JsonCodec.instance
    }
    public static binCodec(): ReindexStatusResult_UEBACodec {
        return ReindexStatusResult_UEBACodec.instance
    }
}

export class ReindexStatusResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ReindexStatusResult): unknown {
        if (this !== ReindexStatusResult_JsonCodec.lazyInstance.value) {
          return ReindexStatusResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "targetProfile": value.targetProfile,
            "total": value.total.toString(),
            "complete": value.complete.toString(),
            "superseded": value.superseded.toString(),
            "failed": value.failed.toString(),
            "pending": value.pending.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ReindexStatusResult {
        if (this !== ReindexStatusResult_JsonCodec .lazyInstance.value) {
            return ReindexStatusResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ReindexStatusResult (
            obj["requestId"] as string,
            obj["targetProfile"] as string,
            BaboonJsonDecode.i64(obj["total"]),
            BaboonJsonDecode.i64(obj["complete"]),
            BaboonJsonDecode.i64(obj["superseded"]),
            BaboonJsonDecode.i64(obj["failed"]),
            BaboonJsonDecode.i64(obj["pending"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ReindexStatusResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ReindexStatusResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ReindexStatusResult'
    public baboonTypeIdentifier() {
        return ReindexStatusResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReindexStatusResult_JsonCodec())
    public static get instance(): ReindexStatusResult_JsonCodec {
        return ReindexStatusResult_JsonCodec.lazyInstance.value
    }
}

export class ReindexStatusResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ReindexStatusResult, writer: BaboonBinWriter): void {
        if (this !== ReindexStatusResult_UEBACodec.lazyInstance.value) {
            ReindexStatusResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI64(buffer, value.total);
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
                
                BinTools.writeI64(buffer, value.superseded);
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
                
                BinTools.writeI64(buffer, value.pending);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeString(writer, value.targetProfile);
            BinTools.writeI64(writer, value.total);
            BinTools.writeI64(writer, value.complete);
            BinTools.writeI64(writer, value.superseded);
            BinTools.writeI64(writer, value.failed);
            BinTools.writeI64(writer, value.pending);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ReindexStatusResult {
        if (this !== ReindexStatusResult_UEBACodec .lazyInstance.value) {
            return ReindexStatusResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const targetProfile = BinTools.readString(reader);
        const total = BinTools.readI64(reader);
        const complete = BinTools.readI64(reader);
        const superseded = BinTools.readI64(reader);
        const failed = BinTools.readI64(reader);
        const pending = BinTools.readI64(reader);
        return new ReindexStatusResult(
            requestId,
            targetProfile,
            total,
            complete,
            superseded,
            failed,
            pending,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ReindexStatusResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ReindexStatusResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ReindexStatusResult'
    public baboonTypeIdentifier() {
        return ReindexStatusResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReindexStatusResult_UEBACodec())
    public static get instance(): ReindexStatusResult_UEBACodec {
        return ReindexStatusResult_UEBACodec.lazyInstance.value
    }
}