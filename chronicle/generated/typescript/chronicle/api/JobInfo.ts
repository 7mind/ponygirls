import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {IndexingFailureStage, IndexingFailureStage_JsonCodec, IndexingFailureStage_UEBACodec} from './IndexingFailureStage.js'
import {JobState, JobState_JsonCodec, JobState_UEBACodec} from './JobState.js'

export class JobInfo implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _sessionId: string;
    private readonly _revision: number;
    private readonly _state: JobState;
    private readonly _attempts: number;
    private readonly _error: string | undefined;
    private readonly _completedWindows: number;
    private readonly _totalWindows: number | undefined;
    private readonly _failureStage: IndexingFailureStage | undefined;

    constructor(id: string, sessionId: string, revision: number, state: JobState, attempts: number, error: string | undefined, completedWindows: number, totalWindows: number | undefined, failureStage: IndexingFailureStage | undefined) {
        this._id = id
        this._sessionId = sessionId
        this._revision = revision
        this._state = state
        this._attempts = attempts
        this._error = error
        this._completedWindows = completedWindows
        this._totalWindows = totalWindows
        this._failureStage = failureStage
    }

    public get id(): string {
        return this._id;
    }
    public get sessionId(): string {
        return this._sessionId;
    }
    public get revision(): number {
        return this._revision;
    }
    public get state(): JobState {
        return this._state;
    }
    public get attempts(): number {
        return this._attempts;
    }
    public get error(): string | undefined {
        return this._error;
    }
    public get completedWindows(): number {
        return this._completedWindows;
    }
    public get totalWindows(): number | undefined {
        return this._totalWindows;
    }
    public get failureStage(): IndexingFailureStage | undefined {
        return this._failureStage;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            sessionId: this._sessionId,
            revision: this._revision,
            state: this._state,
            attempts: this._attempts,
            error: this._error !== undefined ? this._error : undefined,
            completedWindows: this._completedWindows,
            totalWindows: this._totalWindows !== undefined ? this._totalWindows : undefined,
            failureStage: this._failureStage !== undefined ? this._failureStage : undefined
        };
    }

    public with(overrides: {id?: string; sessionId?: string; revision?: number; state?: JobState; attempts?: number; error?: string | undefined; completedWindows?: number; totalWindows?: number | undefined; failureStage?: IndexingFailureStage | undefined}): JobInfo {
        return new JobInfo(
            'id' in overrides ? overrides.id! : this._id,
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'revision' in overrides ? overrides.revision! : this._revision,
            'state' in overrides ? overrides.state! : this._state,
            'attempts' in overrides ? overrides.attempts! : this._attempts,
            'error' in overrides ? overrides.error! : this._error,
            'completedWindows' in overrides ? overrides.completedWindows! : this._completedWindows,
            'totalWindows' in overrides ? overrides.totalWindows! : this._totalWindows,
            'failureStage' in overrides ? overrides.failureStage! : this._failureStage
        );
    }

    public static fromPlain(obj: {id: string; sessionId: string; revision: number; state: JobState; attempts: number; error: string | undefined; completedWindows: number; totalWindows: number | undefined; failureStage: IndexingFailureStage | undefined}): JobInfo {
        return new JobInfo(
            obj.id,
            obj.sessionId,
            obj.revision,
            obj.state,
            obj.attempts,
            obj.error,
            obj.completedWindows,
            obj.totalWindows,
            obj.failureStage
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return JobInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return JobInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#JobInfo'
    public baboonTypeIdentifier() {
        return JobInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return JobInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return JobInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return JobInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): JobInfo_JsonCodec {
        return JobInfo_JsonCodec.instance
    }
    public static binCodec(): JobInfo_UEBACodec {
        return JobInfo_UEBACodec.instance
    }
}

export class JobInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: JobInfo): unknown {
        if (this !== JobInfo_JsonCodec.lazyInstance.value) {
          return JobInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "sessionId": value.sessionId,
            "revision": value.revision,
            "state": JobState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "attempts": value.attempts,
            "error": value.error === undefined ? null : value.error,
            "completedWindows": value.completedWindows,
            "totalWindows": value.totalWindows === undefined ? null : value.totalWindows,
            "failureStage": value.failureStage === undefined ? null : IndexingFailureStage_JsonCodec.instance.encode(BaboonCodecContext.Default, value.failureStage),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): JobInfo {
        if (this !== JobInfo_JsonCodec .lazyInstance.value) {
            return JobInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new JobInfo (
            obj["id"] as string,
            obj["sessionId"] as string,
            BaboonJsonDecode.i32(obj["revision"]),
            JobState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]),
            BaboonJsonDecode.i32(obj["attempts"]),
            obj["error"] === undefined || obj["error"] === null ? undefined : obj["error"] === undefined || obj["error"] === null ? undefined : obj["error"] as string,
            BaboonJsonDecode.i32(obj["completedWindows"]),
            obj["totalWindows"] === undefined || obj["totalWindows"] === null ? undefined : obj["totalWindows"] === undefined || obj["totalWindows"] === null ? undefined : BaboonJsonDecode.i32(obj["totalWindows"]),
            obj["failureStage"] === undefined || obj["failureStage"] === null ? undefined : obj["failureStage"] === undefined || obj["failureStage"] === null ? undefined : IndexingFailureStage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["failureStage"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return JobInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return JobInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#JobInfo'
    public baboonTypeIdentifier() {
        return JobInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JobInfo_JsonCodec())
    public static get instance(): JobInfo_JsonCodec {
        return JobInfo_JsonCodec.lazyInstance.value
    }
}

export class JobInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: JobInfo, writer: BaboonBinWriter): void {
        if (this !== JobInfo_UEBACodec.lazyInstance.value) {
            JobInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.id);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                JobState_UEBACodec.instance.encode(ctx, value.state, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.attempts);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.completedWindows);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.totalWindows === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.totalWindows);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.failureStage === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                IndexingFailureStage_UEBACodec.instance.encode(ctx, value.failureStage, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.id);
            BinTools.writeUuid(writer, value.sessionId);
            BinTools.writeI32(writer, value.revision);
            JobState_UEBACodec.instance.encode(ctx, value.state, writer);
            BinTools.writeI32(writer, value.attempts);
            if (value.error === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.error);
            }
            BinTools.writeI32(writer, value.completedWindows);
            if (value.totalWindows === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.totalWindows);
            }
            if (value.failureStage === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                IndexingFailureStage_UEBACodec.instance.encode(ctx, value.failureStage, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): JobInfo {
        if (this !== JobInfo_UEBACodec .lazyInstance.value) {
            return JobInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readUuid(reader);
        const sessionId = BinTools.readUuid(reader);
        const revision = BinTools.readI32(reader);
        const state = JobState_UEBACodec.instance.decode(ctx, reader);
        const attempts = BinTools.readI32(reader);
        const error = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const completedWindows = BinTools.readI32(reader);
        const totalWindows = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const failureStage = (!BinTools.readBool(reader) ? undefined : IndexingFailureStage_UEBACodec.instance.decode(ctx, reader));
        return new JobInfo(
            id,
            sessionId,
            revision,
            state,
            attempts,
            error,
            completedWindows,
            totalWindows,
            failureStage,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return JobInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return JobInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#JobInfo'
    public baboonTypeIdentifier() {
        return JobInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JobInfo_UEBACodec())
    public static get instance(): JobInfo_UEBACodec {
        return JobInfo_UEBACodec.lazyInstance.value
    }
}