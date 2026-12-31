import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Manifest, Manifest_JsonCodec, Manifest_UEBACodec} from './Manifest.js'

export type Identity = Identity_Declared | Identity_Verified | Identity_Unverified | Identity_Changed

export const Identity = {
    BaboonDomainVersion: '1.0.0',
    BaboonDomainIdentifier: 'ponygirls.models.api',
    BaboonTypeIdentifier: 'ponygirls.models.api/:#Identity',
    BaboonSameInVersions: ["1.0.0"],
    BaboonForwardReadable: { "1.0.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'ponygirls.models.api/:#Identity',
    jsonCodec(): Identity_JsonCodec {
        return Identity_JsonCodec.instance
    },
    binCodec(): Identity_UEBACodec {
        return Identity_UEBACodec.instance
    }
} as const

export class Identity_Declared implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Declared' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Identity_Declared {
        return new Identity_Declared(
            
        );
    }

    public static fromPlain(obj: {}): Identity_Declared {
        return new Identity_Declared(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Declared.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Declared.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Declared'
    public baboonTypeIdentifier() {
        return Identity_Declared.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Identity_Declared.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Identity_Declared.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Identity_Declared.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Declared.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Identity_Declared_JsonCodec {
        return Identity_Declared_JsonCodec.instance
    }
    public static binCodec(): Identity_Declared_UEBACodec {
        return Identity_Declared_UEBACodec.instance
    }
}

export class Identity_Declared_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Identity_Declared): unknown {
        if (this !== Identity_Declared_JsonCodec.lazyInstance.value) {
          return Identity_Declared_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Identity_Declared {
        if (this !== Identity_Declared_JsonCodec .lazyInstance.value) {
            return Identity_Declared_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Identity_Declared (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Declared_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Declared_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Declared'
    public baboonTypeIdentifier() {
        return Identity_Declared_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Declared_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_Declared_JsonCodec())
    public static get instance(): Identity_Declared_JsonCodec {
        return Identity_Declared_JsonCodec.lazyInstance.value
    }
}

export class Identity_Declared_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Identity_Declared, writer: BaboonBinWriter): void {
        if (this !== Identity_Declared_UEBACodec.lazyInstance.value) {
            Identity_Declared_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Identity_Declared {
        if (this !== Identity_Declared_UEBACodec .lazyInstance.value) {
            return Identity_Declared_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Identity_Declared(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Declared_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Declared_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Declared'
    public baboonTypeIdentifier() {
        return Identity_Declared_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Declared_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_Declared_UEBACodec())
    public static get instance(): Identity_Declared_UEBACodec {
        return Identity_Declared_UEBACodec.lazyInstance.value
    }
}

export class Identity_Verified implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Verified' as const;
    private readonly _at: string;

    constructor(at: string) {
        this._at = at
    }

    public get at(): string {
        return this._at;
    }

    public toJSON(): Record<string, unknown> {
        return {
            at: this._at
        };
    }

    public with(overrides: {at?: string}): Identity_Verified {
        return new Identity_Verified(
            'at' in overrides ? overrides.at! : this._at
        );
    }

    public static fromPlain(obj: {at: string}): Identity_Verified {
        return new Identity_Verified(
            obj.at
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Verified.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Verified.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Verified'
    public baboonTypeIdentifier() {
        return Identity_Verified.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Identity_Verified.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Identity_Verified.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Identity_Verified.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Verified.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Identity_Verified_JsonCodec {
        return Identity_Verified_JsonCodec.instance
    }
    public static binCodec(): Identity_Verified_UEBACodec {
        return Identity_Verified_UEBACodec.instance
    }
}

export class Identity_Verified_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Identity_Verified): unknown {
        if (this !== Identity_Verified_JsonCodec.lazyInstance.value) {
          return Identity_Verified_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "at": value.at,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Identity_Verified {
        if (this !== Identity_Verified_JsonCodec .lazyInstance.value) {
            return Identity_Verified_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Identity_Verified (
            obj["at"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Verified_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Verified_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Verified'
    public baboonTypeIdentifier() {
        return Identity_Verified_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Verified_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_Verified_JsonCodec())
    public static get instance(): Identity_Verified_JsonCodec {
        return Identity_Verified_JsonCodec.lazyInstance.value
    }
}

export class Identity_Verified_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Identity_Verified, writer: BaboonBinWriter): void {
        if (this !== Identity_Verified_UEBACodec.lazyInstance.value) {
            Identity_Verified_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.at);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.at);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Identity_Verified {
        if (this !== Identity_Verified_UEBACodec .lazyInstance.value) {
            return Identity_Verified_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const at = BinTools.readString(reader);
        return new Identity_Verified(
            at,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Verified_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Verified_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Verified'
    public baboonTypeIdentifier() {
        return Identity_Verified_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Verified_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_Verified_UEBACodec())
    public static get instance(): Identity_Verified_UEBACodec {
        return Identity_Verified_UEBACodec.lazyInstance.value
    }
}

export class Identity_Unverified implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Unverified' as const;
    private readonly _since: string;

    constructor(since: string) {
        this._since = since
    }

    public get since(): string {
        return this._since;
    }

    public toJSON(): Record<string, unknown> {
        return {
            since: this._since
        };
    }

    public with(overrides: {since?: string}): Identity_Unverified {
        return new Identity_Unverified(
            'since' in overrides ? overrides.since! : this._since
        );
    }

    public static fromPlain(obj: {since: string}): Identity_Unverified {
        return new Identity_Unverified(
            obj.since
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Unverified.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Unverified.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Unverified'
    public baboonTypeIdentifier() {
        return Identity_Unverified.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Identity_Unverified.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Identity_Unverified.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Identity_Unverified.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Unverified.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Identity_Unverified_JsonCodec {
        return Identity_Unverified_JsonCodec.instance
    }
    public static binCodec(): Identity_Unverified_UEBACodec {
        return Identity_Unverified_UEBACodec.instance
    }
}

export class Identity_Unverified_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Identity_Unverified): unknown {
        if (this !== Identity_Unverified_JsonCodec.lazyInstance.value) {
          return Identity_Unverified_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "since": value.since,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Identity_Unverified {
        if (this !== Identity_Unverified_JsonCodec .lazyInstance.value) {
            return Identity_Unverified_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Identity_Unverified (
            obj["since"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Unverified_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Unverified_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Unverified'
    public baboonTypeIdentifier() {
        return Identity_Unverified_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Unverified_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_Unverified_JsonCodec())
    public static get instance(): Identity_Unverified_JsonCodec {
        return Identity_Unverified_JsonCodec.lazyInstance.value
    }
}

export class Identity_Unverified_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Identity_Unverified, writer: BaboonBinWriter): void {
        if (this !== Identity_Unverified_UEBACodec.lazyInstance.value) {
            Identity_Unverified_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.since);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.since);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Identity_Unverified {
        if (this !== Identity_Unverified_UEBACodec .lazyInstance.value) {
            return Identity_Unverified_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const since = BinTools.readString(reader);
        return new Identity_Unverified(
            since,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Unverified_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Unverified_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Unverified'
    public baboonTypeIdentifier() {
        return Identity_Unverified_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Unverified_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_Unverified_UEBACodec())
    public static get instance(): Identity_Unverified_UEBACodec {
        return Identity_Unverified_UEBACodec.lazyInstance.value
    }
}

export class Identity_Changed implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Changed' as const;
    private readonly _since: string;
    private readonly _reported: Manifest;

    constructor(since: string, reported: Manifest) {
        this._since = since
        this._reported = reported
    }

    public get since(): string {
        return this._since;
    }
    public get reported(): Manifest {
        return this._reported;
    }

    public toJSON(): Record<string, unknown> {
        return {
            since: this._since,
            reported: this._reported
        };
    }

    public with(overrides: {since?: string; reported?: Manifest}): Identity_Changed {
        return new Identity_Changed(
            'since' in overrides ? overrides.since! : this._since,
            'reported' in overrides ? overrides.reported! : this._reported
        );
    }

    public static fromPlain(obj: {since: string; reported: Manifest}): Identity_Changed {
        return new Identity_Changed(
            obj.since,
            obj.reported
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Changed.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Changed.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Changed'
    public baboonTypeIdentifier() {
        return Identity_Changed.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Identity_Changed.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Identity_Changed.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Identity_Changed.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Changed.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Identity_Changed_JsonCodec {
        return Identity_Changed_JsonCodec.instance
    }
    public static binCodec(): Identity_Changed_UEBACodec {
        return Identity_Changed_UEBACodec.instance
    }
}

export class Identity_Changed_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Identity_Changed): unknown {
        if (this !== Identity_Changed_JsonCodec.lazyInstance.value) {
          return Identity_Changed_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "since": value.since,
            "reported": Manifest_JsonCodec.instance.encode(BaboonCodecContext.Default, value.reported),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Identity_Changed {
        if (this !== Identity_Changed_JsonCodec .lazyInstance.value) {
            return Identity_Changed_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Identity_Changed (
            obj["since"] as string,
            Manifest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["reported"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Changed_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Changed_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Changed'
    public baboonTypeIdentifier() {
        return Identity_Changed_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Changed_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_Changed_JsonCodec())
    public static get instance(): Identity_Changed_JsonCodec {
        return Identity_Changed_JsonCodec.lazyInstance.value
    }
}

export class Identity_Changed_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Identity_Changed, writer: BaboonBinWriter): void {
        if (this !== Identity_Changed_UEBACodec.lazyInstance.value) {
            Identity_Changed_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.since);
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
                Manifest_UEBACodec.instance.encode(ctx, value.reported, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.since);
            Manifest_UEBACodec.instance.encode(ctx, value.reported, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Identity_Changed {
        if (this !== Identity_Changed_UEBACodec .lazyInstance.value) {
            return Identity_Changed_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const since = BinTools.readString(reader);
        const reported = Manifest_UEBACodec.instance.decode(ctx, reader);
        return new Identity_Changed(
            since,
            reported,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_Changed_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_Changed_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Identity]#Changed'
    public baboonTypeIdentifier() {
        return Identity_Changed_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_Changed_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_Changed_UEBACodec())
    public static get instance(): Identity_Changed_UEBACodec {
        return Identity_Changed_UEBACodec.lazyInstance.value
    }
}


export class Identity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Identity): unknown {
        if (this !== Identity_JsonCodec.lazyInstance.value) {
          return Identity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof Identity_Declared) {
                return { "Declared": Identity_Declared_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Identity_Verified) {
                return { "Verified": Identity_Verified_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Identity_Unverified) {
                return { "Unverified": Identity_Unverified_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Identity_Changed) {
                return { "Changed": Identity_Changed_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Identity {
        if (this !== Identity_JsonCodec .lazyInstance.value) {
            return Identity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Declared": return Identity_Declared_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Verified": return Identity_Verified_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Unverified": return Identity_Unverified_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Changed": return Identity_Changed_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_JsonCodec())
    public static get instance(): Identity_JsonCodec {
        return Identity_JsonCodec.lazyInstance.value
    }
}

export class Identity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Identity, writer: BaboonBinWriter): void {
        if (this !== Identity_UEBACodec.lazyInstance.value) {
            Identity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof Identity_Declared) {
                BinTools.writeByte(writer, 0);
                Identity_Declared_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Identity_Verified) {
                BinTools.writeByte(writer, 1);
                Identity_Verified_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Identity_Unverified) {
                BinTools.writeByte(writer, 2);
                Identity_Unverified_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Identity_Changed) {
                BinTools.writeByte(writer, 3);
                Identity_Changed_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Identity {
        if (this !== Identity_UEBACodec .lazyInstance.value) {
            return Identity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return Identity_Declared_UEBACodec.instance.decode(ctx, reader)
                case 1: return Identity_Verified_UEBACodec.instance.decode(ctx, reader)
                case 2: return Identity_Unverified_UEBACodec.instance.decode(ctx, reader)
                case 3: return Identity_Changed_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Identity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Identity'
    public baboonAdtTypeIdentifier() {
        return Identity_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_UEBACodec())
    public static get instance(): Identity_UEBACodec {
        return Identity_UEBACodec.lazyInstance.value
    }
}