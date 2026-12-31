import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ProjectionInstance, ProjectionInstance_JsonCodec, ProjectionInstance_UEBACodec} from './ProjectionInstance.js'

export class ProjectionStoreIdentity implements BaboonGeneratedLatest {
    private readonly _format: number;
    private readonly _instance: ProjectionInstance;

    constructor(format: number, instance: ProjectionInstance) {
        this._format = format
        this._instance = instance
    }

    public get format(): number {
        return this._format;
    }
    public get instance(): ProjectionInstance {
        return this._instance;
    }

    public toJSON(): Record<string, unknown> {
        return {
            format: this._format,
            instance: this._instance
        };
    }

    public with(overrides: {format?: number; instance?: ProjectionInstance}): ProjectionStoreIdentity {
        return new ProjectionStoreIdentity(
            'format' in overrides ? overrides.format! : this._format,
            'instance' in overrides ? overrides.instance! : this._instance
        );
    }

    public static fromPlain(obj: {format: number; instance: ProjectionInstance}): ProjectionStoreIdentity {
        return new ProjectionStoreIdentity(
            obj.format,
            obj.instance
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionStoreIdentity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionStoreIdentity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionStoreIdentity'
    public baboonTypeIdentifier() {
        return ProjectionStoreIdentity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ProjectionStoreIdentity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ProjectionStoreIdentity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ProjectionStoreIdentity.BaboonMinReaderVersions
    }
    public static jsonCodec(): ProjectionStoreIdentity_JsonCodec {
        return ProjectionStoreIdentity_JsonCodec.instance
    }
    public static binCodec(): ProjectionStoreIdentity_UEBACodec {
        return ProjectionStoreIdentity_UEBACodec.instance
    }
}

export class ProjectionStoreIdentity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionStoreIdentity): unknown {
        if (this !== ProjectionStoreIdentity_JsonCodec.lazyInstance.value) {
          return ProjectionStoreIdentity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "format": value.format,
            "instance": ProjectionInstance_JsonCodec.instance.encode(BaboonCodecContext.Default, value.instance),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ProjectionStoreIdentity {
        if (this !== ProjectionStoreIdentity_JsonCodec .lazyInstance.value) {
            return ProjectionStoreIdentity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ProjectionStoreIdentity (
            BaboonJsonDecode.i32(obj["format"]),
            ProjectionInstance_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["instance"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionStoreIdentity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionStoreIdentity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionStoreIdentity'
    public baboonTypeIdentifier() {
        return ProjectionStoreIdentity_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionStoreIdentity_JsonCodec())
    public static get instance(): ProjectionStoreIdentity_JsonCodec {
        return ProjectionStoreIdentity_JsonCodec.lazyInstance.value
    }
}

export class ProjectionStoreIdentity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionStoreIdentity, writer: BaboonBinWriter): void {
        if (this !== ProjectionStoreIdentity_UEBACodec.lazyInstance.value) {
            ProjectionStoreIdentity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.format);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ProjectionInstance_UEBACodec.instance.encode(ctx, value.instance, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, value.format);
            ProjectionInstance_UEBACodec.instance.encode(ctx, value.instance, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ProjectionStoreIdentity {
        if (this !== ProjectionStoreIdentity_UEBACodec .lazyInstance.value) {
            return ProjectionStoreIdentity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const format = BinTools.readI32(reader);
        const instance = ProjectionInstance_UEBACodec.instance.decode(ctx, reader);
        return new ProjectionStoreIdentity(
            format,
            instance,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionStoreIdentity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionStoreIdentity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionStoreIdentity'
    public baboonTypeIdentifier() {
        return ProjectionStoreIdentity_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionStoreIdentity_UEBACodec())
    public static get instance(): ProjectionStoreIdentity_UEBACodec {
        return ProjectionStoreIdentity_UEBACodec.lazyInstance.value
    }
}