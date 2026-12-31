import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ProjectionInstance implements BaboonGeneratedLatest {
    private readonly _targetId: string;
    private readonly _incarnation: string;

    constructor(targetId: string, incarnation: string) {
        this._targetId = targetId
        this._incarnation = incarnation
    }

    public get targetId(): string {
        return this._targetId;
    }
    public get incarnation(): string {
        return this._incarnation;
    }

    public toJSON(): Record<string, unknown> {
        return {
            targetId: this._targetId,
            incarnation: this._incarnation
        };
    }

    public with(overrides: {targetId?: string; incarnation?: string}): ProjectionInstance {
        return new ProjectionInstance(
            'targetId' in overrides ? overrides.targetId! : this._targetId,
            'incarnation' in overrides ? overrides.incarnation! : this._incarnation
        );
    }

    public static fromPlain(obj: {targetId: string; incarnation: string}): ProjectionInstance {
        return new ProjectionInstance(
            obj.targetId,
            obj.incarnation
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionInstance.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionInstance.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionInstance'
    public baboonTypeIdentifier() {
        return ProjectionInstance.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ProjectionInstance.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ProjectionInstance.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ProjectionInstance.BaboonMinReaderVersions
    }
    public static jsonCodec(): ProjectionInstance_JsonCodec {
        return ProjectionInstance_JsonCodec.instance
    }
    public static binCodec(): ProjectionInstance_UEBACodec {
        return ProjectionInstance_UEBACodec.instance
    }
}

export class ProjectionInstance_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionInstance): unknown {
        if (this !== ProjectionInstance_JsonCodec.lazyInstance.value) {
          return ProjectionInstance_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "targetId": value.targetId,
            "incarnation": value.incarnation,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ProjectionInstance {
        if (this !== ProjectionInstance_JsonCodec .lazyInstance.value) {
            return ProjectionInstance_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ProjectionInstance (
            obj["targetId"] as string,
            obj["incarnation"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionInstance_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionInstance_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionInstance'
    public baboonTypeIdentifier() {
        return ProjectionInstance_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionInstance_JsonCodec())
    public static get instance(): ProjectionInstance_JsonCodec {
        return ProjectionInstance_JsonCodec.lazyInstance.value
    }
}

export class ProjectionInstance_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionInstance, writer: BaboonBinWriter): void {
        if (this !== ProjectionInstance_UEBACodec.lazyInstance.value) {
            ProjectionInstance_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.targetId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.incarnation);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.targetId);
            BinTools.writeUuid(writer, value.incarnation);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ProjectionInstance {
        if (this !== ProjectionInstance_UEBACodec .lazyInstance.value) {
            return ProjectionInstance_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const targetId = BinTools.readString(reader);
        const incarnation = BinTools.readUuid(reader);
        return new ProjectionInstance(
            targetId,
            incarnation,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionInstance_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionInstance_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionInstance'
    public baboonTypeIdentifier() {
        return ProjectionInstance_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionInstance_UEBACodec())
    public static get instance(): ProjectionInstance_UEBACodec {
        return ProjectionInstance_UEBACodec.lazyInstance.value
    }
}