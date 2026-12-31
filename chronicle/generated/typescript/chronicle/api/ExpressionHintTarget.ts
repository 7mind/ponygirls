import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ActivityJobScope, ActivityJobScope_JsonCodec, ActivityJobScope_UEBACodec} from './ActivityJobScope.js'

export type ExpressionHintTarget = ExpressionHintTarget_Archive | ExpressionHintTarget_ActivityCollectors | ExpressionHintTarget_ActivityJobs

export const ExpressionHintTarget = {
    BaboonDomainVersion: '1.9.0',
    BaboonDomainIdentifier: 'chronicle.api',
    BaboonTypeIdentifier: 'chronicle.api/:#ExpressionHintTarget',
    BaboonSameInVersions: ["1.9.0"],
    BaboonForwardReadable: { "1.9.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'chronicle.api/:#ExpressionHintTarget',
    jsonCodec(): ExpressionHintTarget_JsonCodec {
        return ExpressionHintTarget_JsonCodec.instance
    },
    binCodec(): ExpressionHintTarget_UEBACodec {
        return ExpressionHintTarget_UEBACodec.instance
    }
} as const

export class ExpressionHintTarget_Archive implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#Archive' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): ExpressionHintTarget_Archive {
        return new ExpressionHintTarget_Archive(
            
        );
    }

    public static fromPlain(obj: {}): ExpressionHintTarget_Archive {
        return new ExpressionHintTarget_Archive(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintTarget_Archive.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintTarget_Archive.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#Archive'
    public baboonTypeIdentifier() {
        return ExpressionHintTarget_Archive.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ExpressionHintTarget_Archive.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ExpressionHintTarget_Archive.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ExpressionHintTarget_Archive.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonAdtTypeIdentifier() {
        return ExpressionHintTarget_Archive.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ExpressionHintTarget_Archive_JsonCodec {
        return ExpressionHintTarget_Archive_JsonCodec.instance
    }
    public static binCodec(): ExpressionHintTarget_Archive_UEBACodec {
        return ExpressionHintTarget_Archive_UEBACodec.instance
    }
}

export class ExpressionHintTarget_Archive_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintTarget_Archive): unknown {
        if (this !== ExpressionHintTarget_Archive_JsonCodec.lazyInstance.value) {
          return ExpressionHintTarget_Archive_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ExpressionHintTarget_Archive {
        if (this !== ExpressionHintTarget_Archive_JsonCodec .lazyInstance.value) {
            return ExpressionHintTarget_Archive_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ExpressionHintTarget_Archive (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintTarget_Archive_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintTarget_Archive_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#Archive'
    public baboonTypeIdentifier() {
        return ExpressionHintTarget_Archive_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonAdtTypeIdentifier() {
        return ExpressionHintTarget_Archive_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintTarget_Archive_JsonCodec())
    public static get instance(): ExpressionHintTarget_Archive_JsonCodec {
        return ExpressionHintTarget_Archive_JsonCodec.lazyInstance.value
    }
}

export class ExpressionHintTarget_Archive_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintTarget_Archive, writer: BaboonBinWriter): void {
        if (this !== ExpressionHintTarget_Archive_UEBACodec.lazyInstance.value) {
            ExpressionHintTarget_Archive_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ExpressionHintTarget_Archive {
        if (this !== ExpressionHintTarget_Archive_UEBACodec .lazyInstance.value) {
            return ExpressionHintTarget_Archive_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new ExpressionHintTarget_Archive(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintTarget_Archive_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintTarget_Archive_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#Archive'
    public baboonTypeIdentifier() {
        return ExpressionHintTarget_Archive_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonAdtTypeIdentifier() {
        return ExpressionHintTarget_Archive_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintTarget_Archive_UEBACodec())
    public static get instance(): ExpressionHintTarget_Archive_UEBACodec {
        return ExpressionHintTarget_Archive_UEBACodec.lazyInstance.value
    }
}

export class ExpressionHintTarget_ActivityCollectors implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityCollectors' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): ExpressionHintTarget_ActivityCollectors {
        return new ExpressionHintTarget_ActivityCollectors(
            
        );
    }

    public static fromPlain(obj: {}): ExpressionHintTarget_ActivityCollectors {
        return new ExpressionHintTarget_ActivityCollectors(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintTarget_ActivityCollectors.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintTarget_ActivityCollectors.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityCollectors'
    public baboonTypeIdentifier() {
        return ExpressionHintTarget_ActivityCollectors.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ExpressionHintTarget_ActivityCollectors.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ExpressionHintTarget_ActivityCollectors.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ExpressionHintTarget_ActivityCollectors.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonAdtTypeIdentifier() {
        return ExpressionHintTarget_ActivityCollectors.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ExpressionHintTarget_ActivityCollectors_JsonCodec {
        return ExpressionHintTarget_ActivityCollectors_JsonCodec.instance
    }
    public static binCodec(): ExpressionHintTarget_ActivityCollectors_UEBACodec {
        return ExpressionHintTarget_ActivityCollectors_UEBACodec.instance
    }
}

export class ExpressionHintTarget_ActivityCollectors_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintTarget_ActivityCollectors): unknown {
        if (this !== ExpressionHintTarget_ActivityCollectors_JsonCodec.lazyInstance.value) {
          return ExpressionHintTarget_ActivityCollectors_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ExpressionHintTarget_ActivityCollectors {
        if (this !== ExpressionHintTarget_ActivityCollectors_JsonCodec .lazyInstance.value) {
            return ExpressionHintTarget_ActivityCollectors_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ExpressionHintTarget_ActivityCollectors (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintTarget_ActivityCollectors_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintTarget_ActivityCollectors_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityCollectors'
    public baboonTypeIdentifier() {
        return ExpressionHintTarget_ActivityCollectors_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonAdtTypeIdentifier() {
        return ExpressionHintTarget_ActivityCollectors_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintTarget_ActivityCollectors_JsonCodec())
    public static get instance(): ExpressionHintTarget_ActivityCollectors_JsonCodec {
        return ExpressionHintTarget_ActivityCollectors_JsonCodec.lazyInstance.value
    }
}

export class ExpressionHintTarget_ActivityCollectors_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintTarget_ActivityCollectors, writer: BaboonBinWriter): void {
        if (this !== ExpressionHintTarget_ActivityCollectors_UEBACodec.lazyInstance.value) {
            ExpressionHintTarget_ActivityCollectors_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ExpressionHintTarget_ActivityCollectors {
        if (this !== ExpressionHintTarget_ActivityCollectors_UEBACodec .lazyInstance.value) {
            return ExpressionHintTarget_ActivityCollectors_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new ExpressionHintTarget_ActivityCollectors(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintTarget_ActivityCollectors_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintTarget_ActivityCollectors_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityCollectors'
    public baboonTypeIdentifier() {
        return ExpressionHintTarget_ActivityCollectors_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonAdtTypeIdentifier() {
        return ExpressionHintTarget_ActivityCollectors_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintTarget_ActivityCollectors_UEBACodec())
    public static get instance(): ExpressionHintTarget_ActivityCollectors_UEBACodec {
        return ExpressionHintTarget_ActivityCollectors_UEBACodec.lazyInstance.value
    }
}

export class ExpressionHintTarget_ActivityJobs implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityJobs' as const;
    private readonly _scope: ActivityJobScope;
    private readonly _collectorId: string | undefined;

    constructor(scope: ActivityJobScope, collectorId: string | undefined) {
        this._scope = scope
        this._collectorId = collectorId
    }

    public get scope(): ActivityJobScope {
        return this._scope;
    }
    public get collectorId(): string | undefined {
        return this._collectorId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            collectorId: this._collectorId !== undefined ? this._collectorId : undefined
        };
    }

    public with(overrides: {scope?: ActivityJobScope; collectorId?: string | undefined}): ExpressionHintTarget_ActivityJobs {
        return new ExpressionHintTarget_ActivityJobs(
            'scope' in overrides ? overrides.scope! : this._scope,
            'collectorId' in overrides ? overrides.collectorId! : this._collectorId
        );
    }

    public static fromPlain(obj: {scope: ActivityJobScope; collectorId: string | undefined}): ExpressionHintTarget_ActivityJobs {
        return new ExpressionHintTarget_ActivityJobs(
            obj.scope,
            obj.collectorId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintTarget_ActivityJobs.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintTarget_ActivityJobs.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityJobs'
    public baboonTypeIdentifier() {
        return ExpressionHintTarget_ActivityJobs.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ExpressionHintTarget_ActivityJobs.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ExpressionHintTarget_ActivityJobs.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ExpressionHintTarget_ActivityJobs.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonAdtTypeIdentifier() {
        return ExpressionHintTarget_ActivityJobs.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ExpressionHintTarget_ActivityJobs_JsonCodec {
        return ExpressionHintTarget_ActivityJobs_JsonCodec.instance
    }
    public static binCodec(): ExpressionHintTarget_ActivityJobs_UEBACodec {
        return ExpressionHintTarget_ActivityJobs_UEBACodec.instance
    }
}

export class ExpressionHintTarget_ActivityJobs_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintTarget_ActivityJobs): unknown {
        if (this !== ExpressionHintTarget_ActivityJobs_JsonCodec.lazyInstance.value) {
          return ExpressionHintTarget_ActivityJobs_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": ActivityJobScope_JsonCodec.instance.encode(BaboonCodecContext.Default, value.scope),
            "collectorId": value.collectorId === undefined ? null : value.collectorId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ExpressionHintTarget_ActivityJobs {
        if (this !== ExpressionHintTarget_ActivityJobs_JsonCodec .lazyInstance.value) {
            return ExpressionHintTarget_ActivityJobs_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ExpressionHintTarget_ActivityJobs (
            ActivityJobScope_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["scope"]),
            obj["collectorId"] === undefined || obj["collectorId"] === null ? undefined : obj["collectorId"] === undefined || obj["collectorId"] === null ? undefined : obj["collectorId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintTarget_ActivityJobs_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintTarget_ActivityJobs_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityJobs'
    public baboonTypeIdentifier() {
        return ExpressionHintTarget_ActivityJobs_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonAdtTypeIdentifier() {
        return ExpressionHintTarget_ActivityJobs_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintTarget_ActivityJobs_JsonCodec())
    public static get instance(): ExpressionHintTarget_ActivityJobs_JsonCodec {
        return ExpressionHintTarget_ActivityJobs_JsonCodec.lazyInstance.value
    }
}

export class ExpressionHintTarget_ActivityJobs_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintTarget_ActivityJobs, writer: BaboonBinWriter): void {
        if (this !== ExpressionHintTarget_ActivityJobs_UEBACodec.lazyInstance.value) {
            ExpressionHintTarget_ActivityJobs_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                ActivityJobScope_UEBACodec.instance.encode(ctx, value.scope, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.collectorId === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.collectorId);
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
            ActivityJobScope_UEBACodec.instance.encode(ctx, value.scope, writer);
            if (value.collectorId === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.collectorId);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ExpressionHintTarget_ActivityJobs {
        if (this !== ExpressionHintTarget_ActivityJobs_UEBACodec .lazyInstance.value) {
            return ExpressionHintTarget_ActivityJobs_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = ActivityJobScope_UEBACodec.instance.decode(ctx, reader);
        const collectorId = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new ExpressionHintTarget_ActivityJobs(
            scope,
            collectorId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintTarget_ActivityJobs_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintTarget_ActivityJobs_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityJobs'
    public baboonTypeIdentifier() {
        return ExpressionHintTarget_ActivityJobs_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonAdtTypeIdentifier() {
        return ExpressionHintTarget_ActivityJobs_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintTarget_ActivityJobs_UEBACodec())
    public static get instance(): ExpressionHintTarget_ActivityJobs_UEBACodec {
        return ExpressionHintTarget_ActivityJobs_UEBACodec.lazyInstance.value
    }
}


export class ExpressionHintTarget_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintTarget): unknown {
        if (this !== ExpressionHintTarget_JsonCodec.lazyInstance.value) {
          return ExpressionHintTarget_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof ExpressionHintTarget_Archive) {
                return { "Archive": ExpressionHintTarget_Archive_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ExpressionHintTarget_ActivityCollectors) {
                return { "ActivityCollectors": ExpressionHintTarget_ActivityCollectors_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ExpressionHintTarget_ActivityJobs) {
                return { "ActivityJobs": ExpressionHintTarget_ActivityJobs_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ExpressionHintTarget {
        if (this !== ExpressionHintTarget_JsonCodec .lazyInstance.value) {
            return ExpressionHintTarget_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Archive": return ExpressionHintTarget_Archive_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ActivityCollectors": return ExpressionHintTarget_ActivityCollectors_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ActivityJobs": return ExpressionHintTarget_ActivityJobs_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintTarget_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintTarget_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonTypeIdentifier() {
        return ExpressionHintTarget_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonAdtTypeIdentifier() {
        return ExpressionHintTarget_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintTarget_JsonCodec())
    public static get instance(): ExpressionHintTarget_JsonCodec {
        return ExpressionHintTarget_JsonCodec.lazyInstance.value
    }
}

export class ExpressionHintTarget_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintTarget, writer: BaboonBinWriter): void {
        if (this !== ExpressionHintTarget_UEBACodec.lazyInstance.value) {
            ExpressionHintTarget_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof ExpressionHintTarget_Archive) {
                BinTools.writeByte(writer, 0);
                ExpressionHintTarget_Archive_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ExpressionHintTarget_ActivityCollectors) {
                BinTools.writeByte(writer, 1);
                ExpressionHintTarget_ActivityCollectors_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ExpressionHintTarget_ActivityJobs) {
                BinTools.writeByte(writer, 2);
                ExpressionHintTarget_ActivityJobs_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ExpressionHintTarget {
        if (this !== ExpressionHintTarget_UEBACodec .lazyInstance.value) {
            return ExpressionHintTarget_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return ExpressionHintTarget_Archive_UEBACodec.instance.decode(ctx, reader)
                case 1: return ExpressionHintTarget_ActivityCollectors_UEBACodec.instance.decode(ctx, reader)
                case 2: return ExpressionHintTarget_ActivityJobs_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintTarget_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintTarget_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonTypeIdentifier() {
        return ExpressionHintTarget_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#ExpressionHintTarget'
    public baboonAdtTypeIdentifier() {
        return ExpressionHintTarget_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintTarget_UEBACodec())
    public static get instance(): ExpressionHintTarget_UEBACodec {
        return ExpressionHintTarget_UEBACodec.lazyInstance.value
    }
}