import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export type Target = Target_Project | Target_Session

export const Target = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'reins.api',
    BaboonTypeIdentifier: 'reins.api/:#Target',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'reins.api/:#Target',
    jsonCodec(): Target_JsonCodec {
        return Target_JsonCodec.instance
    },
    binCodec(): Target_UEBACodec {
        return Target_UEBACodec.instance
    }
} as const

export class Target_Project implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Target]#Project' as const;
    private readonly _projectKey: string;

    constructor(projectKey: string) {
        this._projectKey = projectKey
    }

    public get projectKey(): string {
        return this._projectKey;
    }

    public toJSON(): Record<string, unknown> {
        return {
            projectKey: this._projectKey
        };
    }

    public with(overrides: {projectKey?: string}): Target_Project {
        return new Target_Project(
            'projectKey' in overrides ? overrides.projectKey! : this._projectKey
        );
    }

    public static fromPlain(obj: {projectKey: string}): Target_Project {
        return new Target_Project(
            obj.projectKey
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Target_Project.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Target_Project.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Target]#Project'
    public baboonTypeIdentifier() {
        return Target_Project.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Target_Project.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Target_Project.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Target_Project.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Target'
    public baboonAdtTypeIdentifier() {
        return Target_Project.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Target_Project_JsonCodec {
        return Target_Project_JsonCodec.instance
    }
    public static binCodec(): Target_Project_UEBACodec {
        return Target_Project_UEBACodec.instance
    }
}

export class Target_Project_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Target_Project): unknown {
        if (this !== Target_Project_JsonCodec.lazyInstance.value) {
          return Target_Project_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "projectKey": value.projectKey,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Target_Project {
        if (this !== Target_Project_JsonCodec .lazyInstance.value) {
            return Target_Project_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Target_Project (
            obj["projectKey"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Target_Project_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Target_Project_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Target]#Project'
    public baboonTypeIdentifier() {
        return Target_Project_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Target'
    public baboonAdtTypeIdentifier() {
        return Target_Project_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Target_Project_JsonCodec())
    public static get instance(): Target_Project_JsonCodec {
        return Target_Project_JsonCodec.lazyInstance.value
    }
}

export class Target_Project_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Target_Project, writer: BaboonBinWriter): void {
        if (this !== Target_Project_UEBACodec.lazyInstance.value) {
            Target_Project_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.projectKey);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.projectKey);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Target_Project {
        if (this !== Target_Project_UEBACodec .lazyInstance.value) {
            return Target_Project_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const projectKey = BinTools.readString(reader);
        return new Target_Project(
            projectKey,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Target_Project_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Target_Project_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Target]#Project'
    public baboonTypeIdentifier() {
        return Target_Project_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Target'
    public baboonAdtTypeIdentifier() {
        return Target_Project_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Target_Project_UEBACodec())
    public static get instance(): Target_Project_UEBACodec {
        return Target_Project_UEBACodec.lazyInstance.value
    }
}

export class Target_Session implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Target]#Session' as const;
    private readonly _route: string;

    constructor(route: string) {
        this._route = route
    }

    public get route(): string {
        return this._route;
    }

    public toJSON(): Record<string, unknown> {
        return {
            route: this._route
        };
    }

    public with(overrides: {route?: string}): Target_Session {
        return new Target_Session(
            'route' in overrides ? overrides.route! : this._route
        );
    }

    public static fromPlain(obj: {route: string}): Target_Session {
        return new Target_Session(
            obj.route
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Target_Session.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Target_Session.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Target]#Session'
    public baboonTypeIdentifier() {
        return Target_Session.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Target_Session.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Target_Session.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Target_Session.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Target'
    public baboonAdtTypeIdentifier() {
        return Target_Session.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Target_Session_JsonCodec {
        return Target_Session_JsonCodec.instance
    }
    public static binCodec(): Target_Session_UEBACodec {
        return Target_Session_UEBACodec.instance
    }
}

export class Target_Session_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Target_Session): unknown {
        if (this !== Target_Session_JsonCodec.lazyInstance.value) {
          return Target_Session_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "route": value.route,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Target_Session {
        if (this !== Target_Session_JsonCodec .lazyInstance.value) {
            return Target_Session_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Target_Session (
            obj["route"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Target_Session_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Target_Session_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Target]#Session'
    public baboonTypeIdentifier() {
        return Target_Session_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Target'
    public baboonAdtTypeIdentifier() {
        return Target_Session_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Target_Session_JsonCodec())
    public static get instance(): Target_Session_JsonCodec {
        return Target_Session_JsonCodec.lazyInstance.value
    }
}

export class Target_Session_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Target_Session, writer: BaboonBinWriter): void {
        if (this !== Target_Session_UEBACodec.lazyInstance.value) {
            Target_Session_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.route);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.route);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Target_Session {
        if (this !== Target_Session_UEBACodec .lazyInstance.value) {
            return Target_Session_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const route = BinTools.readString(reader);
        return new Target_Session(
            route,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Target_Session_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Target_Session_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Target]#Session'
    public baboonTypeIdentifier() {
        return Target_Session_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Target'
    public baboonAdtTypeIdentifier() {
        return Target_Session_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Target_Session_UEBACodec())
    public static get instance(): Target_Session_UEBACodec {
        return Target_Session_UEBACodec.lazyInstance.value
    }
}


export class Target_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Target): unknown {
        if (this !== Target_JsonCodec.lazyInstance.value) {
          return Target_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof Target_Project) {
                return { "Project": Target_Project_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Target_Session) {
                return { "Session": Target_Session_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Target {
        if (this !== Target_JsonCodec .lazyInstance.value) {
            return Target_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Project": return Target_Project_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Session": return Target_Session_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Target_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Target_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Target'
    public baboonTypeIdentifier() {
        return Target_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Target'
    public baboonAdtTypeIdentifier() {
        return Target_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Target_JsonCodec())
    public static get instance(): Target_JsonCodec {
        return Target_JsonCodec.lazyInstance.value
    }
}

export class Target_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Target, writer: BaboonBinWriter): void {
        if (this !== Target_UEBACodec.lazyInstance.value) {
            Target_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof Target_Project) {
                BinTools.writeByte(writer, 0);
                Target_Project_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Target_Session) {
                BinTools.writeByte(writer, 1);
                Target_Session_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Target {
        if (this !== Target_UEBACodec .lazyInstance.value) {
            return Target_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return Target_Project_UEBACodec.instance.decode(ctx, reader)
                case 1: return Target_Session_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Target_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Target_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Target'
    public baboonTypeIdentifier() {
        return Target_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Target'
    public baboonAdtTypeIdentifier() {
        return Target_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Target_UEBACodec())
    public static get instance(): Target_UEBACodec {
        return Target_UEBACodec.lazyInstance.value
    }
}