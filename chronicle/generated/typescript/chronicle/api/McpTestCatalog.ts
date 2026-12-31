import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {McpTestLimits, McpTestLimits_JsonCodec, McpTestLimits_UEBACodec} from './McpTestLimits.js'
import {McpToolDefinition, McpToolDefinition_JsonCodec, McpToolDefinition_UEBACodec} from './McpToolDefinition.js'

export class McpTestCatalog implements BaboonGeneratedLatest {
    private readonly _instanceId: string;
    private readonly _model: string;
    private readonly _modelRevision: string;
    private readonly _maximumOutputTokens: number;
    private readonly _reasoningPolicy: string;
    private readonly _limits: McpTestLimits;
    private readonly _tools: Array<McpToolDefinition>;

    constructor(instanceId: string, model: string, modelRevision: string, maximumOutputTokens: number, reasoningPolicy: string, limits: McpTestLimits, tools: Array<McpToolDefinition>) {
        this._instanceId = instanceId
        this._model = model
        this._modelRevision = modelRevision
        this._maximumOutputTokens = maximumOutputTokens
        this._reasoningPolicy = reasoningPolicy
        this._limits = limits
        this._tools = tools
    }

    public get instanceId(): string {
        return this._instanceId;
    }
    public get model(): string {
        return this._model;
    }
    public get modelRevision(): string {
        return this._modelRevision;
    }
    public get maximumOutputTokens(): number {
        return this._maximumOutputTokens;
    }
    public get reasoningPolicy(): string {
        return this._reasoningPolicy;
    }
    public get limits(): McpTestLimits {
        return this._limits;
    }
    public get tools(): Array<McpToolDefinition> {
        return this._tools;
    }

    public toJSON(): Record<string, unknown> {
        return {
            instanceId: this._instanceId,
            model: this._model,
            modelRevision: this._modelRevision,
            maximumOutputTokens: this._maximumOutputTokens,
            reasoningPolicy: this._reasoningPolicy,
            limits: this._limits,
            tools: this._tools
        };
    }

    public with(overrides: {instanceId?: string; model?: string; modelRevision?: string; maximumOutputTokens?: number; reasoningPolicy?: string; limits?: McpTestLimits; tools?: Array<McpToolDefinition>}): McpTestCatalog {
        return new McpTestCatalog(
            'instanceId' in overrides ? overrides.instanceId! : this._instanceId,
            'model' in overrides ? overrides.model! : this._model,
            'modelRevision' in overrides ? overrides.modelRevision! : this._modelRevision,
            'maximumOutputTokens' in overrides ? overrides.maximumOutputTokens! : this._maximumOutputTokens,
            'reasoningPolicy' in overrides ? overrides.reasoningPolicy! : this._reasoningPolicy,
            'limits' in overrides ? overrides.limits! : this._limits,
            'tools' in overrides ? overrides.tools! : this._tools
        );
    }

    public static fromPlain(obj: {instanceId: string; model: string; modelRevision: string; maximumOutputTokens: number; reasoningPolicy: string; limits: McpTestLimits; tools: Array<McpToolDefinition>}): McpTestCatalog {
        return new McpTestCatalog(
            obj.instanceId,
            obj.model,
            obj.modelRevision,
            obj.maximumOutputTokens,
            obj.reasoningPolicy,
            obj.limits,
            obj.tools
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpTestCatalog.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpTestCatalog.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpTestCatalog'
    public baboonTypeIdentifier() {
        return McpTestCatalog.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return McpTestCatalog.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return McpTestCatalog.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return McpTestCatalog.BaboonMinReaderVersions
    }
    public static jsonCodec(): McpTestCatalog_JsonCodec {
        return McpTestCatalog_JsonCodec.instance
    }
    public static binCodec(): McpTestCatalog_UEBACodec {
        return McpTestCatalog_UEBACodec.instance
    }
}

export class McpTestCatalog_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: McpTestCatalog): unknown {
        if (this !== McpTestCatalog_JsonCodec.lazyInstance.value) {
          return McpTestCatalog_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "instanceId": value.instanceId,
            "model": value.model,
            "modelRevision": value.modelRevision,
            "maximumOutputTokens": value.maximumOutputTokens,
            "reasoningPolicy": value.reasoningPolicy,
            "limits": McpTestLimits_JsonCodec.instance.encode(BaboonCodecContext.Default, value.limits),
            "tools": Array.from(value.tools).map(item => McpToolDefinition_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): McpTestCatalog {
        if (this !== McpTestCatalog_JsonCodec .lazyInstance.value) {
            return McpTestCatalog_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new McpTestCatalog (
            obj["instanceId"] as string,
            obj["model"] as string,
            obj["modelRevision"] as string,
            BaboonJsonDecode.i32(obj["maximumOutputTokens"]),
            obj["reasoningPolicy"] as string,
            McpTestLimits_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["limits"]),
            (obj["tools"] as unknown[]).map(item => McpToolDefinition_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpTestCatalog_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpTestCatalog_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpTestCatalog'
    public baboonTypeIdentifier() {
        return McpTestCatalog_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new McpTestCatalog_JsonCodec())
    public static get instance(): McpTestCatalog_JsonCodec {
        return McpTestCatalog_JsonCodec.lazyInstance.value
    }
}

export class McpTestCatalog_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: McpTestCatalog, writer: BaboonBinWriter): void {
        if (this !== McpTestCatalog_UEBACodec.lazyInstance.value) {
            McpTestCatalog_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.model);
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
                BinTools.writeString(buffer, value.modelRevision);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.maximumOutputTokens);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.reasoningPolicy);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                McpTestLimits_UEBACodec.instance.encode(ctx, value.limits, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 45)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.tools).length);
            for (const item of value.tools) {
                McpToolDefinition_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeString(writer, value.model);
            BinTools.writeString(writer, value.modelRevision);
            BinTools.writeI32(writer, value.maximumOutputTokens);
            BinTools.writeString(writer, value.reasoningPolicy);
            McpTestLimits_UEBACodec.instance.encode(ctx, value.limits, writer);
            BinTools.writeI32(writer, Array.from(value.tools).length);
            for (const item of value.tools) {
                McpToolDefinition_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): McpTestCatalog {
        if (this !== McpTestCatalog_UEBACodec .lazyInstance.value) {
            return McpTestCatalog_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const instanceId = BinTools.readUuid(reader);
        const model = BinTools.readString(reader);
        const modelRevision = BinTools.readString(reader);
        const maximumOutputTokens = BinTools.readI32(reader);
        const reasoningPolicy = BinTools.readString(reader);
        const limits = McpTestLimits_UEBACodec.instance.decode(ctx, reader);
        const tools = Array.from({ length: BinTools.readCount(reader) }, () => McpToolDefinition_UEBACodec.instance.decode(ctx, reader));
        return new McpTestCatalog(
            instanceId,
            model,
            modelRevision,
            maximumOutputTokens,
            reasoningPolicy,
            limits,
            tools,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpTestCatalog_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpTestCatalog_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpTestCatalog'
    public baboonTypeIdentifier() {
        return McpTestCatalog_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new McpTestCatalog_UEBACodec())
    public static get instance(): McpTestCatalog_UEBACodec {
        return McpTestCatalog_UEBACodec.lazyInstance.value
    }
}