import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CoordinatorFence, CoordinatorFence_JsonCodec, CoordinatorFence_UEBACodec} from './CoordinatorFence.js'
import {CurationAuditPayload, CurationAuditPayload_JsonCodec, CurationAuditPayload_UEBACodec} from './CurationAuditPayload.js'
import {CurationAuditStage, CurationAuditStage_JsonCodec, CurationAuditStage_UEBACodec} from './CurationAuditStage.js'

export class CurationAuditRecord implements BaboonGeneratedLatest {
    private readonly _attemptId: string;
    private readonly _scope: string;
    private readonly _fence: CoordinatorFence;
    private readonly _ordinal: number;
    private readonly _stage: CurationAuditStage;
    private readonly _requestDigest: string;
    private readonly _payload: CurationAuditPayload | undefined;
    private readonly _observedAt: string;

    constructor(attemptId: string, scope: string, fence: CoordinatorFence, ordinal: number, stage: CurationAuditStage, requestDigest: string, payload: CurationAuditPayload | undefined, observedAt: string) {
        this._attemptId = attemptId
        this._scope = scope
        this._fence = fence
        this._ordinal = ordinal
        this._stage = stage
        this._requestDigest = requestDigest
        this._payload = payload
        this._observedAt = observedAt
    }

    public get attemptId(): string {
        return this._attemptId;
    }
    public get scope(): string {
        return this._scope;
    }
    public get fence(): CoordinatorFence {
        return this._fence;
    }
    public get ordinal(): number {
        return this._ordinal;
    }
    public get stage(): CurationAuditStage {
        return this._stage;
    }
    public get requestDigest(): string {
        return this._requestDigest;
    }
    public get payload(): CurationAuditPayload | undefined {
        return this._payload;
    }
    public get observedAt(): string {
        return this._observedAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            attemptId: this._attemptId,
            scope: this._scope,
            fence: this._fence,
            ordinal: this._ordinal,
            stage: this._stage,
            requestDigest: this._requestDigest,
            payload: this._payload !== undefined ? this._payload : undefined,
            observedAt: this._observedAt
        };
    }

    public with(overrides: {attemptId?: string; scope?: string; fence?: CoordinatorFence; ordinal?: number; stage?: CurationAuditStage; requestDigest?: string; payload?: CurationAuditPayload | undefined; observedAt?: string}): CurationAuditRecord {
        return new CurationAuditRecord(
            'attemptId' in overrides ? overrides.attemptId! : this._attemptId,
            'scope' in overrides ? overrides.scope! : this._scope,
            'fence' in overrides ? overrides.fence! : this._fence,
            'ordinal' in overrides ? overrides.ordinal! : this._ordinal,
            'stage' in overrides ? overrides.stage! : this._stage,
            'requestDigest' in overrides ? overrides.requestDigest! : this._requestDigest,
            'payload' in overrides ? overrides.payload! : this._payload,
            'observedAt' in overrides ? overrides.observedAt! : this._observedAt
        );
    }

    public static fromPlain(obj: {attemptId: string; scope: string; fence: CoordinatorFence; ordinal: number; stage: CurationAuditStage; requestDigest: string; payload: CurationAuditPayload | undefined; observedAt: string}): CurationAuditRecord {
        return new CurationAuditRecord(
            obj.attemptId,
            obj.scope,
            obj.fence,
            obj.ordinal,
            obj.stage,
            obj.requestDigest,
            obj.payload,
            obj.observedAt
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAuditRecord.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAuditRecord.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAuditRecord'
    public baboonTypeIdentifier() {
        return CurationAuditRecord.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CurationAuditRecord.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CurationAuditRecord.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CurationAuditRecord.BaboonMinReaderVersions
    }
    public static jsonCodec(): CurationAuditRecord_JsonCodec {
        return CurationAuditRecord_JsonCodec.instance
    }
    public static binCodec(): CurationAuditRecord_UEBACodec {
        return CurationAuditRecord_UEBACodec.instance
    }
}

export class CurationAuditRecord_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationAuditRecord): unknown {
        if (this !== CurationAuditRecord_JsonCodec.lazyInstance.value) {
          return CurationAuditRecord_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "attemptId": value.attemptId,
            "scope": value.scope,
            "fence": CoordinatorFence_JsonCodec.instance.encode(BaboonCodecContext.Default, value.fence),
            "ordinal": value.ordinal,
            "stage": CurationAuditStage_JsonCodec.instance.encode(BaboonCodecContext.Default, value.stage),
            "requestDigest": value.requestDigest,
            "payload": value.payload === undefined ? null : CurationAuditPayload_JsonCodec.instance.encode(BaboonCodecContext.Default, value.payload),
            "observedAt": value.observedAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationAuditRecord {
        if (this !== CurationAuditRecord_JsonCodec .lazyInstance.value) {
            return CurationAuditRecord_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CurationAuditRecord (
            obj["attemptId"] as string,
            obj["scope"] as string,
            CoordinatorFence_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["fence"]),
            BaboonJsonDecode.i32(obj["ordinal"]),
            CurationAuditStage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["stage"]),
            obj["requestDigest"] as string,
            obj["payload"] === undefined || obj["payload"] === null ? undefined : obj["payload"] === undefined || obj["payload"] === null ? undefined : CurationAuditPayload_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["payload"]),
            obj["observedAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAuditRecord_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAuditRecord_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAuditRecord'
    public baboonTypeIdentifier() {
        return CurationAuditRecord_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAuditRecord_JsonCodec())
    public static get instance(): CurationAuditRecord_JsonCodec {
        return CurationAuditRecord_JsonCodec.lazyInstance.value
    }
}

export class CurationAuditRecord_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationAuditRecord, writer: BaboonBinWriter): void {
        if (this !== CurationAuditRecord_UEBACodec.lazyInstance.value) {
            CurationAuditRecord_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.attemptId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.scope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                CoordinatorFence_UEBACodec.instance.encode(ctx, value.fence, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 25)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.ordinal);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                CurationAuditStage_UEBACodec.instance.encode(ctx, value.stage, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.requestDigest);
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
                if (value.payload === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                CurationAuditPayload_UEBACodec.instance.encode(ctx, value.payload, buffer);
            }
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
                BinTools.writeString(buffer, value.observedAt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.attemptId);
            BinTools.writeString(writer, value.scope);
            CoordinatorFence_UEBACodec.instance.encode(ctx, value.fence, writer);
            BinTools.writeI32(writer, value.ordinal);
            CurationAuditStage_UEBACodec.instance.encode(ctx, value.stage, writer);
            BinTools.writeString(writer, value.requestDigest);
            if (value.payload === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                CurationAuditPayload_UEBACodec.instance.encode(ctx, value.payload, writer);
            }
            BinTools.writeString(writer, value.observedAt);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationAuditRecord {
        if (this !== CurationAuditRecord_UEBACodec .lazyInstance.value) {
            return CurationAuditRecord_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const attemptId = BinTools.readUuid(reader);
        const scope = BinTools.readString(reader);
        const fence = CoordinatorFence_UEBACodec.instance.decode(ctx, reader);
        const ordinal = BinTools.readI32(reader);
        const stage = CurationAuditStage_UEBACodec.instance.decode(ctx, reader);
        const requestDigest = BinTools.readString(reader);
        const payload = (!BinTools.readBool(reader) ? undefined : CurationAuditPayload_UEBACodec.instance.decode(ctx, reader));
        const observedAt = BinTools.readString(reader);
        return new CurationAuditRecord(
            attemptId,
            scope,
            fence,
            ordinal,
            stage,
            requestDigest,
            payload,
            observedAt,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAuditRecord_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAuditRecord_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAuditRecord'
    public baboonTypeIdentifier() {
        return CurationAuditRecord_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAuditRecord_UEBACodec())
    public static get instance(): CurationAuditRecord_UEBACodec {
        return CurationAuditRecord_UEBACodec.lazyInstance.value
    }
}