import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ContextRecordInput, ContextRecordInput_JsonCodec, ContextRecordInput_UEBACodec} from './ContextRecordInput.js'
import {Operation, Operation_JsonCodec, Operation_UEBACodec} from './Operation.js'

export class ApplyRequest implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _requestId: string;
    private readonly _expectedGeneration: bigint;
    private readonly _operations: Array<Operation>;
    private readonly _contributionContext: ContextRecordInput | undefined;

    constructor(scope: string, requestId: string, expectedGeneration: bigint, operations: Array<Operation>, contributionContext: ContextRecordInput | undefined) {
        this._scope = scope
        this._requestId = requestId
        this._expectedGeneration = expectedGeneration
        this._operations = operations
        this._contributionContext = contributionContext
    }

    public get scope(): string {
        return this._scope;
    }
    public get requestId(): string {
        return this._requestId;
    }
    public get expectedGeneration(): bigint {
        return this._expectedGeneration;
    }
    public get operations(): Array<Operation> {
        return this._operations;
    }
    public get contributionContext(): ContextRecordInput | undefined {
        return this._contributionContext;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            requestId: this._requestId,
            expectedGeneration: this._expectedGeneration,
            operations: this._operations,
            contributionContext: this._contributionContext !== undefined ? this._contributionContext : undefined
        };
    }

    public with(overrides: {scope?: string; requestId?: string; expectedGeneration?: bigint; operations?: Array<Operation>; contributionContext?: ContextRecordInput | undefined}): ApplyRequest {
        return new ApplyRequest(
            'scope' in overrides ? overrides.scope! : this._scope,
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'expectedGeneration' in overrides ? overrides.expectedGeneration! : this._expectedGeneration,
            'operations' in overrides ? overrides.operations! : this._operations,
            'contributionContext' in overrides ? overrides.contributionContext! : this._contributionContext
        );
    }

    public static fromPlain(obj: {scope: string; requestId: string; expectedGeneration: bigint; operations: Array<Operation>; contributionContext: ContextRecordInput | undefined}): ApplyRequest {
        return new ApplyRequest(
            obj.scope,
            obj.requestId,
            obj.expectedGeneration,
            obj.operations,
            obj.contributionContext
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplyRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplyRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ApplyRequest'
    public baboonTypeIdentifier() {
        return ApplyRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ApplyRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ApplyRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ApplyRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): ApplyRequest_JsonCodec {
        return ApplyRequest_JsonCodec.instance
    }
    public static binCodec(): ApplyRequest_UEBACodec {
        return ApplyRequest_UEBACodec.instance
    }
}

export class ApplyRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ApplyRequest): unknown {
        if (this !== ApplyRequest_JsonCodec.lazyInstance.value) {
          return ApplyRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "requestId": value.requestId,
            "expectedGeneration": value.expectedGeneration.toString(),
            "operations": Array.from(value.operations).map(item => Operation_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "contributionContext": value.contributionContext === undefined ? null : ContextRecordInput_JsonCodec.instance.encode(BaboonCodecContext.Default, value.contributionContext),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ApplyRequest {
        if (this !== ApplyRequest_JsonCodec .lazyInstance.value) {
            return ApplyRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ApplyRequest (
            obj["scope"] as string,
            obj["requestId"] as string,
            BaboonJsonDecode.i64(obj["expectedGeneration"]),
            (obj["operations"] as unknown[]).map(item => Operation_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["contributionContext"] === undefined || obj["contributionContext"] === null ? undefined : obj["contributionContext"] === undefined || obj["contributionContext"] === null ? undefined : ContextRecordInput_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["contributionContext"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplyRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplyRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ApplyRequest'
    public baboonTypeIdentifier() {
        return ApplyRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ApplyRequest_JsonCodec())
    public static get instance(): ApplyRequest_JsonCodec {
        return ApplyRequest_JsonCodec.lazyInstance.value
    }
}

export class ApplyRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ApplyRequest, writer: BaboonBinWriter): void {
        if (this !== ApplyRequest_UEBACodec.lazyInstance.value) {
            ApplyRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI64(buffer, value.expectedGeneration);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.operations).length);
            for (const item of value.operations) {
                Operation_UEBACodec.instance.encode(ctx, item, buffer);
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
                if (value.contributionContext === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ContextRecordInput_UEBACodec.instance.encode(ctx, value.contributionContext, buffer);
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
            BinTools.writeString(writer, value.scope);
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeI64(writer, value.expectedGeneration);
            BinTools.writeI32(writer, Array.from(value.operations).length);
            for (const item of value.operations) {
                Operation_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.contributionContext === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ContextRecordInput_UEBACodec.instance.encode(ctx, value.contributionContext, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ApplyRequest {
        if (this !== ApplyRequest_UEBACodec .lazyInstance.value) {
            return ApplyRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const requestId = BinTools.readUuid(reader);
        const expectedGeneration = BinTools.readI64(reader);
        const operations = Array.from({ length: BinTools.readCount(reader) }, () => Operation_UEBACodec.instance.decode(ctx, reader));
        const contributionContext = (!BinTools.readBool(reader) ? undefined : ContextRecordInput_UEBACodec.instance.decode(ctx, reader));
        return new ApplyRequest(
            scope,
            requestId,
            expectedGeneration,
            operations,
            contributionContext,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplyRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplyRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ApplyRequest'
    public baboonTypeIdentifier() {
        return ApplyRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ApplyRequest_UEBACodec())
    public static get instance(): ApplyRequest_UEBACodec {
        return ApplyRequest_UEBACodec.lazyInstance.value
    }
}