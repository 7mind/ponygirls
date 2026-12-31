import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ProjectionTargetOrigin {
    Head = "Head",
    Outbox = "Outbox"
}

export const ProjectionTargetOrigin_values: ReadonlyArray<ProjectionTargetOrigin> = [
    ProjectionTargetOrigin.Head,
    ProjectionTargetOrigin.Outbox
] as const;

export function ProjectionTargetOrigin_parse(s: string): ProjectionTargetOrigin {
    const found = ProjectionTargetOrigin_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ProjectionTargetOrigin variant: " + s);
    }
    return found;
}

export class ProjectionTargetOrigin_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionTargetOrigin): unknown {
        if (this !== ProjectionTargetOrigin_JsonCodec.lazyInstance.value) {
          return ProjectionTargetOrigin_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ProjectionTargetOrigin {
        if (this !== ProjectionTargetOrigin_JsonCodec .lazyInstance.value) {
            return ProjectionTargetOrigin_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ProjectionTargetOrigin_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionTargetOrigin_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionTargetOrigin_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionTargetOrigin'
    public baboonTypeIdentifier() {
        return ProjectionTargetOrigin_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionTargetOrigin_JsonCodec())
    public static get instance(): ProjectionTargetOrigin_JsonCodec {
        return ProjectionTargetOrigin_JsonCodec.lazyInstance.value
    }
}

export class ProjectionTargetOrigin_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionTargetOrigin, writer: BaboonBinWriter): void {
        if (this !== ProjectionTargetOrigin_UEBACodec.lazyInstance.value) {
            ProjectionTargetOrigin_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Head": BinTools.writeByte(writer, 0); break;
                case "Outbox": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ProjectionTargetOrigin {
        if (this !== ProjectionTargetOrigin_UEBACodec .lazyInstance.value) {
            return ProjectionTargetOrigin_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Head" as ProjectionTargetOrigin;
                case 1: return "Outbox" as ProjectionTargetOrigin;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionTargetOrigin_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionTargetOrigin_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionTargetOrigin'
    public baboonTypeIdentifier() {
        return ProjectionTargetOrigin_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionTargetOrigin_UEBACodec())
    public static get instance(): ProjectionTargetOrigin_UEBACodec {
        return ProjectionTargetOrigin_UEBACodec.lazyInstance.value
    }
}