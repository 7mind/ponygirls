import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Actor, Actor_JsonCodec, Actor_UEBACodec} from './Actor.js'
import {CapsuleCut, CapsuleCut_JsonCodec, CapsuleCut_UEBACodec} from './CapsuleCut.js'
import {ContextRecord, ContextRecord_JsonCodec, ContextRecord_UEBACodec} from './ContextRecord.js'
import {DeliveryBoundary, DeliveryBoundary_JsonCodec, DeliveryBoundary_UEBACodec} from './DeliveryBoundary.js'
import {DeliveryCutComparison, DeliveryCutComparison_JsonCodec, DeliveryCutComparison_UEBACodec} from './DeliveryCutComparison.js'
import {ReportedBoundaryDigest, ReportedBoundaryDigest_JsonCodec, ReportedBoundaryDigest_UEBACodec} from './ReportedBoundaryDigest.js'
import {RequestTrace, RequestTrace_JsonCodec, RequestTrace_UEBACodec} from './RequestTrace.js'

export class DeliveryReceipt implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _requestId: string;
    private readonly _owner: Actor;
    private readonly _scope: string;
    private readonly _capsuleId: string;
    private readonly _capsulePayloadDigest: string;
    private readonly _workContext: string;
    private readonly _reportedContext: ContextRecord;
    private readonly _boundary: DeliveryBoundary;
    private readonly _reportedAt: string | undefined;
    private readonly _reportedBoundaryPayload: ReportedBoundaryDigest | undefined;
    private readonly _receivedAt: string;
    private readonly _ingress: RequestTrace;
    private readonly _observedCut: CapsuleCut;
    private readonly _cutComparison: DeliveryCutComparison;

    constructor(id: string, requestId: string, owner: Actor, scope: string, capsuleId: string, capsulePayloadDigest: string, workContext: string, reportedContext: ContextRecord, boundary: DeliveryBoundary, reportedAt: string | undefined, reportedBoundaryPayload: ReportedBoundaryDigest | undefined, receivedAt: string, ingress: RequestTrace, observedCut: CapsuleCut, cutComparison: DeliveryCutComparison) {
        this._id = id
        this._requestId = requestId
        this._owner = owner
        this._scope = scope
        this._capsuleId = capsuleId
        this._capsulePayloadDigest = capsulePayloadDigest
        this._workContext = workContext
        this._reportedContext = reportedContext
        this._boundary = boundary
        this._reportedAt = reportedAt
        this._reportedBoundaryPayload = reportedBoundaryPayload
        this._receivedAt = receivedAt
        this._ingress = ingress
        this._observedCut = observedCut
        this._cutComparison = cutComparison
    }

    public get id(): string {
        return this._id;
    }
    public get requestId(): string {
        return this._requestId;
    }
    public get owner(): Actor {
        return this._owner;
    }
    public get scope(): string {
        return this._scope;
    }
    public get capsuleId(): string {
        return this._capsuleId;
    }
    public get capsulePayloadDigest(): string {
        return this._capsulePayloadDigest;
    }
    public get workContext(): string {
        return this._workContext;
    }
    public get reportedContext(): ContextRecord {
        return this._reportedContext;
    }
    public get boundary(): DeliveryBoundary {
        return this._boundary;
    }
    public get reportedAt(): string | undefined {
        return this._reportedAt;
    }
    public get reportedBoundaryPayload(): ReportedBoundaryDigest | undefined {
        return this._reportedBoundaryPayload;
    }
    public get receivedAt(): string {
        return this._receivedAt;
    }
    public get ingress(): RequestTrace {
        return this._ingress;
    }
    public get observedCut(): CapsuleCut {
        return this._observedCut;
    }
    public get cutComparison(): DeliveryCutComparison {
        return this._cutComparison;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            requestId: this._requestId,
            owner: this._owner,
            scope: this._scope,
            capsuleId: this._capsuleId,
            capsulePayloadDigest: this._capsulePayloadDigest,
            workContext: this._workContext,
            reportedContext: this._reportedContext,
            boundary: this._boundary,
            reportedAt: this._reportedAt !== undefined ? this._reportedAt : undefined,
            reportedBoundaryPayload: this._reportedBoundaryPayload !== undefined ? this._reportedBoundaryPayload : undefined,
            receivedAt: this._receivedAt,
            ingress: this._ingress,
            observedCut: this._observedCut,
            cutComparison: this._cutComparison
        };
    }

    public with(overrides: {id?: string; requestId?: string; owner?: Actor; scope?: string; capsuleId?: string; capsulePayloadDigest?: string; workContext?: string; reportedContext?: ContextRecord; boundary?: DeliveryBoundary; reportedAt?: string | undefined; reportedBoundaryPayload?: ReportedBoundaryDigest | undefined; receivedAt?: string; ingress?: RequestTrace; observedCut?: CapsuleCut; cutComparison?: DeliveryCutComparison}): DeliveryReceipt {
        return new DeliveryReceipt(
            'id' in overrides ? overrides.id! : this._id,
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'owner' in overrides ? overrides.owner! : this._owner,
            'scope' in overrides ? overrides.scope! : this._scope,
            'capsuleId' in overrides ? overrides.capsuleId! : this._capsuleId,
            'capsulePayloadDigest' in overrides ? overrides.capsulePayloadDigest! : this._capsulePayloadDigest,
            'workContext' in overrides ? overrides.workContext! : this._workContext,
            'reportedContext' in overrides ? overrides.reportedContext! : this._reportedContext,
            'boundary' in overrides ? overrides.boundary! : this._boundary,
            'reportedAt' in overrides ? overrides.reportedAt! : this._reportedAt,
            'reportedBoundaryPayload' in overrides ? overrides.reportedBoundaryPayload! : this._reportedBoundaryPayload,
            'receivedAt' in overrides ? overrides.receivedAt! : this._receivedAt,
            'ingress' in overrides ? overrides.ingress! : this._ingress,
            'observedCut' in overrides ? overrides.observedCut! : this._observedCut,
            'cutComparison' in overrides ? overrides.cutComparison! : this._cutComparison
        );
    }

    public static fromPlain(obj: {id: string; requestId: string; owner: Actor; scope: string; capsuleId: string; capsulePayloadDigest: string; workContext: string; reportedContext: ContextRecord; boundary: DeliveryBoundary; reportedAt: string | undefined; reportedBoundaryPayload: ReportedBoundaryDigest | undefined; receivedAt: string; ingress: RequestTrace; observedCut: CapsuleCut; cutComparison: DeliveryCutComparison}): DeliveryReceipt {
        return new DeliveryReceipt(
            obj.id,
            obj.requestId,
            obj.owner,
            obj.scope,
            obj.capsuleId,
            obj.capsulePayloadDigest,
            obj.workContext,
            obj.reportedContext,
            obj.boundary,
            obj.reportedAt,
            obj.reportedBoundaryPayload,
            obj.receivedAt,
            obj.ingress,
            obj.observedCut,
            obj.cutComparison
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return DeliveryReceipt.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return DeliveryReceipt.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#DeliveryReceipt'
    public baboonTypeIdentifier() {
        return DeliveryReceipt.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return DeliveryReceipt.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return DeliveryReceipt.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return DeliveryReceipt.BaboonMinReaderVersions
    }
    public static jsonCodec(): DeliveryReceipt_JsonCodec {
        return DeliveryReceipt_JsonCodec.instance
    }
    public static binCodec(): DeliveryReceipt_UEBACodec {
        return DeliveryReceipt_UEBACodec.instance
    }
}

export class DeliveryReceipt_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: DeliveryReceipt): unknown {
        if (this !== DeliveryReceipt_JsonCodec.lazyInstance.value) {
          return DeliveryReceipt_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "requestId": value.requestId,
            "owner": Actor_JsonCodec.instance.encode(BaboonCodecContext.Default, value.owner),
            "scope": value.scope,
            "capsuleId": value.capsuleId,
            "capsulePayloadDigest": value.capsulePayloadDigest,
            "workContext": value.workContext,
            "reportedContext": ContextRecord_JsonCodec.instance.encode(BaboonCodecContext.Default, value.reportedContext),
            "boundary": DeliveryBoundary_JsonCodec.instance.encode(BaboonCodecContext.Default, value.boundary),
            "reportedAt": value.reportedAt === undefined ? null : value.reportedAt,
            "reportedBoundaryPayload": value.reportedBoundaryPayload === undefined ? null : ReportedBoundaryDigest_JsonCodec.instance.encode(BaboonCodecContext.Default, value.reportedBoundaryPayload),
            "receivedAt": value.receivedAt,
            "ingress": RequestTrace_JsonCodec.instance.encode(BaboonCodecContext.Default, value.ingress),
            "observedCut": CapsuleCut_JsonCodec.instance.encode(BaboonCodecContext.Default, value.observedCut),
            "cutComparison": DeliveryCutComparison_JsonCodec.instance.encode(BaboonCodecContext.Default, value.cutComparison),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): DeliveryReceipt {
        if (this !== DeliveryReceipt_JsonCodec .lazyInstance.value) {
            return DeliveryReceipt_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new DeliveryReceipt (
            obj["id"] as string,
            obj["requestId"] as string,
            Actor_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["owner"]),
            obj["scope"] as string,
            obj["capsuleId"] as string,
            obj["capsulePayloadDigest"] as string,
            obj["workContext"] as string,
            ContextRecord_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["reportedContext"]),
            DeliveryBoundary_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["boundary"]),
            obj["reportedAt"] === undefined || obj["reportedAt"] === null ? undefined : obj["reportedAt"] === undefined || obj["reportedAt"] === null ? undefined : obj["reportedAt"] as string,
            obj["reportedBoundaryPayload"] === undefined || obj["reportedBoundaryPayload"] === null ? undefined : obj["reportedBoundaryPayload"] === undefined || obj["reportedBoundaryPayload"] === null ? undefined : ReportedBoundaryDigest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["reportedBoundaryPayload"]),
            obj["receivedAt"] as string,
            RequestTrace_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["ingress"]),
            CapsuleCut_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["observedCut"]),
            DeliveryCutComparison_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["cutComparison"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return DeliveryReceipt_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return DeliveryReceipt_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#DeliveryReceipt'
    public baboonTypeIdentifier() {
        return DeliveryReceipt_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DeliveryReceipt_JsonCodec())
    public static get instance(): DeliveryReceipt_JsonCodec {
        return DeliveryReceipt_JsonCodec.lazyInstance.value
    }
}

export class DeliveryReceipt_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: DeliveryReceipt, writer: BaboonBinWriter): void {
        if (this !== DeliveryReceipt_UEBACodec.lazyInstance.value) {
            DeliveryReceipt_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Actor_UEBACodec.instance.encode(ctx, value.owner, buffer);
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
                BinTools.writeString(buffer, value.scope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.capsuleId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.capsulePayloadDigest);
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
                BinTools.writeString(buffer, value.workContext);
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
                ContextRecord_UEBACodec.instance.encode(ctx, value.reportedContext, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                DeliveryBoundary_UEBACodec.instance.encode(ctx, value.boundary, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.reportedAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.reportedAt);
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
                if (value.reportedBoundaryPayload === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ReportedBoundaryDigest_UEBACodec.instance.encode(ctx, value.reportedBoundaryPayload, buffer);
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
                BinTools.writeString(buffer, value.receivedAt);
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
                RequestTrace_UEBACodec.instance.encode(ctx, value.ingress, buffer);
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
                CapsuleCut_UEBACodec.instance.encode(ctx, value.observedCut, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                DeliveryCutComparison_UEBACodec.instance.encode(ctx, value.cutComparison, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.id);
            BinTools.writeUuid(writer, value.requestId);
            Actor_UEBACodec.instance.encode(ctx, value.owner, writer);
            BinTools.writeString(writer, value.scope);
            BinTools.writeUuid(writer, value.capsuleId);
            BinTools.writeString(writer, value.capsulePayloadDigest);
            BinTools.writeString(writer, value.workContext);
            ContextRecord_UEBACodec.instance.encode(ctx, value.reportedContext, writer);
            DeliveryBoundary_UEBACodec.instance.encode(ctx, value.boundary, writer);
            if (value.reportedAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.reportedAt);
            }
            if (value.reportedBoundaryPayload === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ReportedBoundaryDigest_UEBACodec.instance.encode(ctx, value.reportedBoundaryPayload, writer);
            }
            BinTools.writeString(writer, value.receivedAt);
            RequestTrace_UEBACodec.instance.encode(ctx, value.ingress, writer);
            CapsuleCut_UEBACodec.instance.encode(ctx, value.observedCut, writer);
            DeliveryCutComparison_UEBACodec.instance.encode(ctx, value.cutComparison, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): DeliveryReceipt {
        if (this !== DeliveryReceipt_UEBACodec .lazyInstance.value) {
            return DeliveryReceipt_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 10);
        if (ctx.useIndices && indexCount !== 10) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readUuid(reader);
        const requestId = BinTools.readUuid(reader);
        const owner = Actor_UEBACodec.instance.decode(ctx, reader);
        const scope = BinTools.readString(reader);
        const capsuleId = BinTools.readUuid(reader);
        const capsulePayloadDigest = BinTools.readString(reader);
        const workContext = BinTools.readString(reader);
        const reportedContext = ContextRecord_UEBACodec.instance.decode(ctx, reader);
        const boundary = DeliveryBoundary_UEBACodec.instance.decode(ctx, reader);
        const reportedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const reportedBoundaryPayload = (!BinTools.readBool(reader) ? undefined : ReportedBoundaryDigest_UEBACodec.instance.decode(ctx, reader));
        const receivedAt = BinTools.readString(reader);
        const ingress = RequestTrace_UEBACodec.instance.decode(ctx, reader);
        const observedCut = CapsuleCut_UEBACodec.instance.decode(ctx, reader);
        const cutComparison = DeliveryCutComparison_UEBACodec.instance.decode(ctx, reader);
        return new DeliveryReceipt(
            id,
            requestId,
            owner,
            scope,
            capsuleId,
            capsulePayloadDigest,
            workContext,
            reportedContext,
            boundary,
            reportedAt,
            reportedBoundaryPayload,
            receivedAt,
            ingress,
            observedCut,
            cutComparison,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return DeliveryReceipt_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return DeliveryReceipt_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#DeliveryReceipt'
    public baboonTypeIdentifier() {
        return DeliveryReceipt_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DeliveryReceipt_UEBACodec())
    public static get instance(): DeliveryReceipt_UEBACodec {
        return DeliveryReceipt_UEBACodec.lazyInstance.value
    }
}