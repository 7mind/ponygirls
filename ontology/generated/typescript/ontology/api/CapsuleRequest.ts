import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ContextRecordInput, ContextRecordInput_JsonCodec, ContextRecordInput_UEBACodec} from './ContextRecordInput.js'

export class CapsuleRequest implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _requestId: string;
    private readonly _workContext: string;
    private readonly _reportedContext: ContextRecordInput | undefined;
    private readonly _expectedFrontier: bigint;
    private readonly _previousCapsuleId: string | undefined;

    constructor(scope: string, requestId: string, workContext: string, reportedContext: ContextRecordInput | undefined, expectedFrontier: bigint, previousCapsuleId: string | undefined) {
        this._scope = scope
        this._requestId = requestId
        this._workContext = workContext
        this._reportedContext = reportedContext
        this._expectedFrontier = expectedFrontier
        this._previousCapsuleId = previousCapsuleId
    }

    public get scope(): string {
        return this._scope;
    }
    public get requestId(): string {
        return this._requestId;
    }
    public get workContext(): string {
        return this._workContext;
    }
    public get reportedContext(): ContextRecordInput | undefined {
        return this._reportedContext;
    }
    public get expectedFrontier(): bigint {
        return this._expectedFrontier;
    }
    public get previousCapsuleId(): string | undefined {
        return this._previousCapsuleId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            requestId: this._requestId,
            workContext: this._workContext,
            reportedContext: this._reportedContext !== undefined ? this._reportedContext : undefined,
            expectedFrontier: this._expectedFrontier,
            previousCapsuleId: this._previousCapsuleId !== undefined ? this._previousCapsuleId : undefined
        };
    }

    public with(overrides: {scope?: string; requestId?: string; workContext?: string; reportedContext?: ContextRecordInput | undefined; expectedFrontier?: bigint; previousCapsuleId?: string | undefined}): CapsuleRequest {
        return new CapsuleRequest(
            'scope' in overrides ? overrides.scope! : this._scope,
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'workContext' in overrides ? overrides.workContext! : this._workContext,
            'reportedContext' in overrides ? overrides.reportedContext! : this._reportedContext,
            'expectedFrontier' in overrides ? overrides.expectedFrontier! : this._expectedFrontier,
            'previousCapsuleId' in overrides ? overrides.previousCapsuleId! : this._previousCapsuleId
        );
    }

    public static fromPlain(obj: {scope: string; requestId: string; workContext: string; reportedContext: ContextRecordInput | undefined; expectedFrontier: bigint; previousCapsuleId: string | undefined}): CapsuleRequest {
        return new CapsuleRequest(
            obj.scope,
            obj.requestId,
            obj.workContext,
            obj.reportedContext,
            obj.expectedFrontier,
            obj.previousCapsuleId
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleRequest'
    public baboonTypeIdentifier() {
        return CapsuleRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CapsuleRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CapsuleRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CapsuleRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): CapsuleRequest_JsonCodec {
        return CapsuleRequest_JsonCodec.instance
    }
    public static binCodec(): CapsuleRequest_UEBACodec {
        return CapsuleRequest_UEBACodec.instance
    }
}

export class CapsuleRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CapsuleRequest): unknown {
        if (this !== CapsuleRequest_JsonCodec.lazyInstance.value) {
          return CapsuleRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "requestId": value.requestId,
            "workContext": value.workContext,
            "reportedContext": value.reportedContext === undefined ? null : ContextRecordInput_JsonCodec.instance.encode(BaboonCodecContext.Default, value.reportedContext),
            "expectedFrontier": value.expectedFrontier.toString(),
            "previousCapsuleId": value.previousCapsuleId === undefined ? null : value.previousCapsuleId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CapsuleRequest {
        if (this !== CapsuleRequest_JsonCodec .lazyInstance.value) {
            return CapsuleRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CapsuleRequest (
            obj["scope"] as string,
            obj["requestId"] as string,
            obj["workContext"] as string,
            obj["reportedContext"] === undefined || obj["reportedContext"] === null ? undefined : obj["reportedContext"] === undefined || obj["reportedContext"] === null ? undefined : ContextRecordInput_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["reportedContext"]),
            BaboonJsonDecode.i64(obj["expectedFrontier"]),
            obj["previousCapsuleId"] === undefined || obj["previousCapsuleId"] === null ? undefined : obj["previousCapsuleId"] === undefined || obj["previousCapsuleId"] === null ? undefined : obj["previousCapsuleId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleRequest'
    public baboonTypeIdentifier() {
        return CapsuleRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsuleRequest_JsonCodec())
    public static get instance(): CapsuleRequest_JsonCodec {
        return CapsuleRequest_JsonCodec.lazyInstance.value
    }
}

export class CapsuleRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CapsuleRequest, writer: BaboonBinWriter): void {
        if (this !== CapsuleRequest_UEBACodec.lazyInstance.value) {
            CapsuleRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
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
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
                if (value.reportedContext === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ContextRecordInput_UEBACodec.instance.encode(ctx, value.reportedContext, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.expectedFrontier);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.previousCapsuleId === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeUuid(buffer, value.previousCapsuleId);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([17, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.scope);
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeString(writer, value.workContext);
            if (value.reportedContext === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ContextRecordInput_UEBACodec.instance.encode(ctx, value.reportedContext, writer);
            }
            BinTools.writeI64(writer, value.expectedFrontier);
            if (value.previousCapsuleId === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeUuid(writer, value.previousCapsuleId);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CapsuleRequest {
        if (this !== CapsuleRequest_UEBACodec .lazyInstance.value) {
            return CapsuleRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const requestId = BinTools.readUuid(reader);
        const workContext = BinTools.readString(reader);
        const reportedContext = (!BinTools.readBool(reader) ? undefined : ContextRecordInput_UEBACodec.instance.decode(ctx, reader));
        const expectedFrontier = BinTools.readI64(reader);
        const previousCapsuleId = (!BinTools.readBool(reader) ? undefined : BinTools.readUuid(reader));
        return new CapsuleRequest(
            scope,
            requestId,
            workContext,
            reportedContext,
            expectedFrontier,
            previousCapsuleId,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleRequest'
    public baboonTypeIdentifier() {
        return CapsuleRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsuleRequest_UEBACodec())
    public static get instance(): CapsuleRequest_UEBACodec {
        return CapsuleRequest_UEBACodec.lazyInstance.value
    }
}