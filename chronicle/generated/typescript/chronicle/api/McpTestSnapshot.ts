import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Failure, Failure_JsonCodec, Failure_UEBACodec} from './Failure.js'
import {McpTestEvent, McpTestEvent_JsonCodec, McpTestEvent_UEBACodec} from './McpTestEvent.js'
import {McpTestState, McpTestState_JsonCodec, McpTestState_UEBACodec} from './McpTestState.js'

export class McpTestSnapshot implements BaboonGeneratedLatest {
    private readonly _instanceId: string;
    private readonly _runId: string;
    private readonly _state: McpTestState;
    private readonly _observedAt: string;
    private readonly _events: Array<McpTestEvent>;
    private readonly _lastSequence: bigint;
    private readonly _hasMore: boolean;
    private readonly _failure: Failure | undefined;

    constructor(instanceId: string, runId: string, state: McpTestState, observedAt: string, events: Array<McpTestEvent>, lastSequence: bigint, hasMore: boolean, failure: Failure | undefined) {
        this._instanceId = instanceId
        this._runId = runId
        this._state = state
        this._observedAt = observedAt
        this._events = events
        this._lastSequence = lastSequence
        this._hasMore = hasMore
        this._failure = failure
    }

    public get instanceId(): string {
        return this._instanceId;
    }
    public get runId(): string {
        return this._runId;
    }
    public get state(): McpTestState {
        return this._state;
    }
    public get observedAt(): string {
        return this._observedAt;
    }
    public get events(): Array<McpTestEvent> {
        return this._events;
    }
    public get lastSequence(): bigint {
        return this._lastSequence;
    }
    public get hasMore(): boolean {
        return this._hasMore;
    }
    public get failure(): Failure | undefined {
        return this._failure;
    }

    public toJSON(): Record<string, unknown> {
        return {
            instanceId: this._instanceId,
            runId: this._runId,
            state: this._state,
            observedAt: this._observedAt,
            events: this._events,
            lastSequence: this._lastSequence,
            hasMore: this._hasMore,
            failure: this._failure !== undefined ? this._failure : undefined
        };
    }

    public with(overrides: {instanceId?: string; runId?: string; state?: McpTestState; observedAt?: string; events?: Array<McpTestEvent>; lastSequence?: bigint; hasMore?: boolean; failure?: Failure | undefined}): McpTestSnapshot {
        return new McpTestSnapshot(
            'instanceId' in overrides ? overrides.instanceId! : this._instanceId,
            'runId' in overrides ? overrides.runId! : this._runId,
            'state' in overrides ? overrides.state! : this._state,
            'observedAt' in overrides ? overrides.observedAt! : this._observedAt,
            'events' in overrides ? overrides.events! : this._events,
            'lastSequence' in overrides ? overrides.lastSequence! : this._lastSequence,
            'hasMore' in overrides ? overrides.hasMore! : this._hasMore,
            'failure' in overrides ? overrides.failure! : this._failure
        );
    }

    public static fromPlain(obj: {instanceId: string; runId: string; state: McpTestState; observedAt: string; events: Array<McpTestEvent>; lastSequence: bigint; hasMore: boolean; failure: Failure | undefined}): McpTestSnapshot {
        return new McpTestSnapshot(
            obj.instanceId,
            obj.runId,
            obj.state,
            obj.observedAt,
            obj.events,
            obj.lastSequence,
            obj.hasMore,
            obj.failure
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpTestSnapshot.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpTestSnapshot.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpTestSnapshot'
    public baboonTypeIdentifier() {
        return McpTestSnapshot.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return McpTestSnapshot.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return McpTestSnapshot.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return McpTestSnapshot.BaboonMinReaderVersions
    }
    public static jsonCodec(): McpTestSnapshot_JsonCodec {
        return McpTestSnapshot_JsonCodec.instance
    }
    public static binCodec(): McpTestSnapshot_UEBACodec {
        return McpTestSnapshot_UEBACodec.instance
    }
}

export class McpTestSnapshot_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: McpTestSnapshot): unknown {
        if (this !== McpTestSnapshot_JsonCodec.lazyInstance.value) {
          return McpTestSnapshot_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "instanceId": value.instanceId,
            "runId": value.runId,
            "state": McpTestState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "observedAt": value.observedAt,
            "events": Array.from(value.events).map(item => McpTestEvent_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "lastSequence": value.lastSequence.toString(),
            "hasMore": value.hasMore,
            "failure": value.failure === undefined ? null : Failure_JsonCodec.instance.encode(BaboonCodecContext.Default, value.failure),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): McpTestSnapshot {
        if (this !== McpTestSnapshot_JsonCodec .lazyInstance.value) {
            return McpTestSnapshot_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new McpTestSnapshot (
            obj["instanceId"] as string,
            obj["runId"] as string,
            McpTestState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]),
            obj["observedAt"] as string,
            (obj["events"] as unknown[]).map(item => McpTestEvent_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i64(obj["lastSequence"]),
            obj["hasMore"] as boolean,
            obj["failure"] === undefined || obj["failure"] === null ? undefined : obj["failure"] === undefined || obj["failure"] === null ? undefined : Failure_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["failure"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpTestSnapshot_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpTestSnapshot_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpTestSnapshot'
    public baboonTypeIdentifier() {
        return McpTestSnapshot_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new McpTestSnapshot_JsonCodec())
    public static get instance(): McpTestSnapshot_JsonCodec {
        return McpTestSnapshot_JsonCodec.lazyInstance.value
    }
}

export class McpTestSnapshot_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: McpTestSnapshot, writer: BaboonBinWriter): void {
        if (this !== McpTestSnapshot_UEBACodec.lazyInstance.value) {
            McpTestSnapshot_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.instanceId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
                
                McpTestState_UEBACodec.instance.encode(ctx, value.state, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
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
                BinTools.writeI32(buffer, Array.from(value.events).length);
            for (const item of value.events) {
                McpTestEvent_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.lastSequence);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.hasMore);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.failure === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Failure_UEBACodec.instance.encode(ctx, value.failure, buffer);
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
            BinTools.writeUuid(writer, value.instanceId);
            BinTools.writeUuid(writer, value.runId);
            McpTestState_UEBACodec.instance.encode(ctx, value.state, writer);
            BinTools.writeString(writer, value.observedAt);
            BinTools.writeI32(writer, Array.from(value.events).length);
            for (const item of value.events) {
                McpTestEvent_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI64(writer, value.lastSequence);
            BinTools.writeBool(writer, value.hasMore);
            if (value.failure === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Failure_UEBACodec.instance.encode(ctx, value.failure, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): McpTestSnapshot {
        if (this !== McpTestSnapshot_UEBACodec .lazyInstance.value) {
            return McpTestSnapshot_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const instanceId = BinTools.readUuid(reader);
        const runId = BinTools.readUuid(reader);
        const state = McpTestState_UEBACodec.instance.decode(ctx, reader);
        const observedAt = BinTools.readString(reader);
        const events = Array.from({ length: BinTools.readCount(reader) }, () => McpTestEvent_UEBACodec.instance.decode(ctx, reader));
        const lastSequence = BinTools.readI64(reader);
        const hasMore = BinTools.readBool(reader);
        const failure = (!BinTools.readBool(reader) ? undefined : Failure_UEBACodec.instance.decode(ctx, reader));
        return new McpTestSnapshot(
            instanceId,
            runId,
            state,
            observedAt,
            events,
            lastSequence,
            hasMore,
            failure,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpTestSnapshot_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpTestSnapshot_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpTestSnapshot'
    public baboonTypeIdentifier() {
        return McpTestSnapshot_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new McpTestSnapshot_UEBACodec())
    public static get instance(): McpTestSnapshot_UEBACodec {
        return McpTestSnapshot_UEBACodec.lazyInstance.value
    }
}