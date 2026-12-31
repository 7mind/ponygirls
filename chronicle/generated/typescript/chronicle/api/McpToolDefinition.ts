import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class McpToolDefinition implements BaboonGeneratedLatest {
    private readonly _name: string;
    private readonly _description: string;
    private readonly _inputSchemaJson: string;

    constructor(name: string, description: string, inputSchemaJson: string) {
        this._name = name
        this._description = description
        this._inputSchemaJson = inputSchemaJson
    }

    public get name(): string {
        return this._name;
    }
    public get description(): string {
        return this._description;
    }
    public get inputSchemaJson(): string {
        return this._inputSchemaJson;
    }

    public toJSON(): Record<string, unknown> {
        return {
            name: this._name,
            description: this._description,
            inputSchemaJson: this._inputSchemaJson
        };
    }

    public with(overrides: {name?: string; description?: string; inputSchemaJson?: string}): McpToolDefinition {
        return new McpToolDefinition(
            'name' in overrides ? overrides.name! : this._name,
            'description' in overrides ? overrides.description! : this._description,
            'inputSchemaJson' in overrides ? overrides.inputSchemaJson! : this._inputSchemaJson
        );
    }

    public static fromPlain(obj: {name: string; description: string; inputSchemaJson: string}): McpToolDefinition {
        return new McpToolDefinition(
            obj.name,
            obj.description,
            obj.inputSchemaJson
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpToolDefinition.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpToolDefinition.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpToolDefinition'
    public baboonTypeIdentifier() {
        return McpToolDefinition.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return McpToolDefinition.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return McpToolDefinition.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return McpToolDefinition.BaboonMinReaderVersions
    }
    public static jsonCodec(): McpToolDefinition_JsonCodec {
        return McpToolDefinition_JsonCodec.instance
    }
    public static binCodec(): McpToolDefinition_UEBACodec {
        return McpToolDefinition_UEBACodec.instance
    }
}

export class McpToolDefinition_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: McpToolDefinition): unknown {
        if (this !== McpToolDefinition_JsonCodec.lazyInstance.value) {
          return McpToolDefinition_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
            "description": value.description,
            "inputSchemaJson": value.inputSchemaJson,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): McpToolDefinition {
        if (this !== McpToolDefinition_JsonCodec .lazyInstance.value) {
            return McpToolDefinition_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new McpToolDefinition (
            obj["name"] as string,
            obj["description"] as string,
            obj["inputSchemaJson"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpToolDefinition_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpToolDefinition_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpToolDefinition'
    public baboonTypeIdentifier() {
        return McpToolDefinition_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new McpToolDefinition_JsonCodec())
    public static get instance(): McpToolDefinition_JsonCodec {
        return McpToolDefinition_JsonCodec.lazyInstance.value
    }
}

export class McpToolDefinition_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: McpToolDefinition, writer: BaboonBinWriter): void {
        if (this !== McpToolDefinition_UEBACodec.lazyInstance.value) {
            McpToolDefinition_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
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
                BinTools.writeString(buffer, value.description);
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
                BinTools.writeString(buffer, value.inputSchemaJson);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.name);
            BinTools.writeString(writer, value.description);
            BinTools.writeString(writer, value.inputSchemaJson);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): McpToolDefinition {
        if (this !== McpToolDefinition_UEBACodec .lazyInstance.value) {
            return McpToolDefinition_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        const description = BinTools.readString(reader);
        const inputSchemaJson = BinTools.readString(reader);
        return new McpToolDefinition(
            name,
            description,
            inputSchemaJson,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpToolDefinition_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpToolDefinition_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpToolDefinition'
    public baboonTypeIdentifier() {
        return McpToolDefinition_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new McpToolDefinition_UEBACodec())
    public static get instance(): McpToolDefinition_UEBACodec {
        return McpToolDefinition_UEBACodec.lazyInstance.value
    }
}