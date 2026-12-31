import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ArtifactKind, ArtifactKind_JsonCodec, ArtifactKind_UEBACodec} from './ArtifactKind.js'
import {ArtifactPatch, ArtifactPatch_JsonCodec, ArtifactPatch_UEBACodec} from './ArtifactPatch.js'
import {CatalogueQuery, CatalogueQuery_JsonCodec, CatalogueQuery_UEBACodec} from './CatalogueQuery.js'
import {ManifestEntry, ManifestEntry_JsonCodec, ManifestEntry_UEBACodec} from './ManifestEntry.js'
import {SearchQuery, SearchQuery_JsonCodec, SearchQuery_UEBACodec} from './SearchQuery.js'
import {ValueChange, ValueChange_JsonCodec, ValueChange_UEBACodec} from './ValueChange.js'
import {Visibility, Visibility_JsonCodec, Visibility_UEBACodec} from './Visibility.js'

export type Command = Command_Version | Command_GetCapabilities | Command_Login | Command_Logout | Command_Whoami | Command_ListArtifacts | Command_InitUpload | Command_GetArtifact | Command_PatchArtifact | Command_DeleteArtifact | Command_RotateExternalPassword | Command_GetExternalPassword | Command_GetManifest | Command_GetUploadStatus | Command_FinishUpload | Command_CreateGrant | Command_Search | Command_GetValues | Command_PutValues | Command_SetEditable | Command_ListEdits

export const Command = {
    BaboonDomainVersion: '1.0.0',
    BaboonDomainIdentifier: 'manure.api',
    BaboonTypeIdentifier: 'manure.api/:#Command',
    BaboonSameInVersions: ["1.0.0"],
    BaboonForwardReadable: { "1.0.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'manure.api/:#Command',
    jsonCodec(): Command_JsonCodec {
        return Command_JsonCodec.instance
    },
    binCodec(): Command_UEBACodec {
        return Command_UEBACodec.instance
    }
} as const

export class Command_Version implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#Version' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Command_Version {
        return new Command_Version(
            
        );
    }

    public static fromPlain(obj: {}): Command_Version {
        return new Command_Version(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Version.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Version.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Version'
    public baboonTypeIdentifier() {
        return Command_Version.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_Version.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_Version.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_Version.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Version.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_Version_JsonCodec {
        return Command_Version_JsonCodec.instance
    }
    public static binCodec(): Command_Version_UEBACodec {
        return Command_Version_UEBACodec.instance
    }
}

export class Command_Version_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_Version): unknown {
        if (this !== Command_Version_JsonCodec.lazyInstance.value) {
          return Command_Version_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_Version {
        if (this !== Command_Version_JsonCodec .lazyInstance.value) {
            return Command_Version_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_Version (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Version_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Version_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Version'
    public baboonTypeIdentifier() {
        return Command_Version_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Version_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Version_JsonCodec())
    public static get instance(): Command_Version_JsonCodec {
        return Command_Version_JsonCodec.lazyInstance.value
    }
}

export class Command_Version_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_Version, writer: BaboonBinWriter): void {
        if (this !== Command_Version_UEBACodec.lazyInstance.value) {
            Command_Version_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_Version {
        if (this !== Command_Version_UEBACodec .lazyInstance.value) {
            return Command_Version_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Command_Version(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Version_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Version_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Version'
    public baboonTypeIdentifier() {
        return Command_Version_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Version_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Version_UEBACodec())
    public static get instance(): Command_Version_UEBACodec {
        return Command_Version_UEBACodec.lazyInstance.value
    }
}

export class Command_GetCapabilities implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#GetCapabilities' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Command_GetCapabilities {
        return new Command_GetCapabilities(
            
        );
    }

    public static fromPlain(obj: {}): Command_GetCapabilities {
        return new Command_GetCapabilities(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetCapabilities.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetCapabilities.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetCapabilities'
    public baboonTypeIdentifier() {
        return Command_GetCapabilities.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_GetCapabilities.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_GetCapabilities.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_GetCapabilities.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetCapabilities.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_GetCapabilities_JsonCodec {
        return Command_GetCapabilities_JsonCodec.instance
    }
    public static binCodec(): Command_GetCapabilities_UEBACodec {
        return Command_GetCapabilities_UEBACodec.instance
    }
}

export class Command_GetCapabilities_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetCapabilities): unknown {
        if (this !== Command_GetCapabilities_JsonCodec.lazyInstance.value) {
          return Command_GetCapabilities_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_GetCapabilities {
        if (this !== Command_GetCapabilities_JsonCodec .lazyInstance.value) {
            return Command_GetCapabilities_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_GetCapabilities (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetCapabilities_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetCapabilities_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetCapabilities'
    public baboonTypeIdentifier() {
        return Command_GetCapabilities_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetCapabilities_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetCapabilities_JsonCodec())
    public static get instance(): Command_GetCapabilities_JsonCodec {
        return Command_GetCapabilities_JsonCodec.lazyInstance.value
    }
}

export class Command_GetCapabilities_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetCapabilities, writer: BaboonBinWriter): void {
        if (this !== Command_GetCapabilities_UEBACodec.lazyInstance.value) {
            Command_GetCapabilities_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_GetCapabilities {
        if (this !== Command_GetCapabilities_UEBACodec .lazyInstance.value) {
            return Command_GetCapabilities_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Command_GetCapabilities(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetCapabilities_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetCapabilities_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetCapabilities'
    public baboonTypeIdentifier() {
        return Command_GetCapabilities_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetCapabilities_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetCapabilities_UEBACodec())
    public static get instance(): Command_GetCapabilities_UEBACodec {
        return Command_GetCapabilities_UEBACodec.lazyInstance.value
    }
}

export class Command_Login implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#Login' as const;
    private readonly _token: string;

    constructor(token: string) {
        this._token = token
    }

    public get token(): string {
        return this._token;
    }

    public toJSON(): Record<string, unknown> {
        return {
            token: this._token
        };
    }

    public with(overrides: {token?: string}): Command_Login {
        return new Command_Login(
            'token' in overrides ? overrides.token! : this._token
        );
    }

    public static fromPlain(obj: {token: string}): Command_Login {
        return new Command_Login(
            obj.token
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Login.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Login.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Login'
    public baboonTypeIdentifier() {
        return Command_Login.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_Login.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_Login.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_Login.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Login.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_Login_JsonCodec {
        return Command_Login_JsonCodec.instance
    }
    public static binCodec(): Command_Login_UEBACodec {
        return Command_Login_UEBACodec.instance
    }
}

export class Command_Login_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_Login): unknown {
        if (this !== Command_Login_JsonCodec.lazyInstance.value) {
          return Command_Login_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "token": value.token,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_Login {
        if (this !== Command_Login_JsonCodec .lazyInstance.value) {
            return Command_Login_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_Login (
            obj["token"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Login_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Login_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Login'
    public baboonTypeIdentifier() {
        return Command_Login_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Login_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Login_JsonCodec())
    public static get instance(): Command_Login_JsonCodec {
        return Command_Login_JsonCodec.lazyInstance.value
    }
}

export class Command_Login_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_Login, writer: BaboonBinWriter): void {
        if (this !== Command_Login_UEBACodec.lazyInstance.value) {
            Command_Login_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.token);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.token);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_Login {
        if (this !== Command_Login_UEBACodec .lazyInstance.value) {
            return Command_Login_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const token = BinTools.readString(reader);
        return new Command_Login(
            token,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Login_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Login_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Login'
    public baboonTypeIdentifier() {
        return Command_Login_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Login_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Login_UEBACodec())
    public static get instance(): Command_Login_UEBACodec {
        return Command_Login_UEBACodec.lazyInstance.value
    }
}

export class Command_Logout implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#Logout' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Command_Logout {
        return new Command_Logout(
            
        );
    }

    public static fromPlain(obj: {}): Command_Logout {
        return new Command_Logout(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Logout.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Logout.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Logout'
    public baboonTypeIdentifier() {
        return Command_Logout.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_Logout.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_Logout.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_Logout.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Logout.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_Logout_JsonCodec {
        return Command_Logout_JsonCodec.instance
    }
    public static binCodec(): Command_Logout_UEBACodec {
        return Command_Logout_UEBACodec.instance
    }
}

export class Command_Logout_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_Logout): unknown {
        if (this !== Command_Logout_JsonCodec.lazyInstance.value) {
          return Command_Logout_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_Logout {
        if (this !== Command_Logout_JsonCodec .lazyInstance.value) {
            return Command_Logout_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_Logout (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Logout_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Logout_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Logout'
    public baboonTypeIdentifier() {
        return Command_Logout_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Logout_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Logout_JsonCodec())
    public static get instance(): Command_Logout_JsonCodec {
        return Command_Logout_JsonCodec.lazyInstance.value
    }
}

export class Command_Logout_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_Logout, writer: BaboonBinWriter): void {
        if (this !== Command_Logout_UEBACodec.lazyInstance.value) {
            Command_Logout_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_Logout {
        if (this !== Command_Logout_UEBACodec .lazyInstance.value) {
            return Command_Logout_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Command_Logout(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Logout_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Logout_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Logout'
    public baboonTypeIdentifier() {
        return Command_Logout_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Logout_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Logout_UEBACodec())
    public static get instance(): Command_Logout_UEBACodec {
        return Command_Logout_UEBACodec.lazyInstance.value
    }
}

export class Command_Whoami implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#Whoami' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Command_Whoami {
        return new Command_Whoami(
            
        );
    }

    public static fromPlain(obj: {}): Command_Whoami {
        return new Command_Whoami(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Whoami.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Whoami.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Whoami'
    public baboonTypeIdentifier() {
        return Command_Whoami.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_Whoami.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_Whoami.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_Whoami.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Whoami.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_Whoami_JsonCodec {
        return Command_Whoami_JsonCodec.instance
    }
    public static binCodec(): Command_Whoami_UEBACodec {
        return Command_Whoami_UEBACodec.instance
    }
}

export class Command_Whoami_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_Whoami): unknown {
        if (this !== Command_Whoami_JsonCodec.lazyInstance.value) {
          return Command_Whoami_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_Whoami {
        if (this !== Command_Whoami_JsonCodec .lazyInstance.value) {
            return Command_Whoami_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_Whoami (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Whoami_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Whoami_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Whoami'
    public baboonTypeIdentifier() {
        return Command_Whoami_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Whoami_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Whoami_JsonCodec())
    public static get instance(): Command_Whoami_JsonCodec {
        return Command_Whoami_JsonCodec.lazyInstance.value
    }
}

export class Command_Whoami_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_Whoami, writer: BaboonBinWriter): void {
        if (this !== Command_Whoami_UEBACodec.lazyInstance.value) {
            Command_Whoami_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_Whoami {
        if (this !== Command_Whoami_UEBACodec .lazyInstance.value) {
            return Command_Whoami_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Command_Whoami(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Whoami_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Whoami_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Whoami'
    public baboonTypeIdentifier() {
        return Command_Whoami_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Whoami_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Whoami_UEBACodec())
    public static get instance(): Command_Whoami_UEBACodec {
        return Command_Whoami_UEBACodec.lazyInstance.value
    }
}

export class Command_ListArtifacts implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#ListArtifacts' as const;
    private readonly _query: CatalogueQuery;

    constructor(query: CatalogueQuery) {
        this._query = query
    }

    public get query(): CatalogueQuery {
        return this._query;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query
        };
    }

    public with(overrides: {query?: CatalogueQuery}): Command_ListArtifacts {
        return new Command_ListArtifacts(
            'query' in overrides ? overrides.query! : this._query
        );
    }

    public static fromPlain(obj: {query: CatalogueQuery}): Command_ListArtifacts {
        return new Command_ListArtifacts(
            obj.query
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_ListArtifacts.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_ListArtifacts.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListArtifacts'
    public baboonTypeIdentifier() {
        return Command_ListArtifacts.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_ListArtifacts.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_ListArtifacts.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_ListArtifacts.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ListArtifacts.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_ListArtifacts_JsonCodec {
        return Command_ListArtifacts_JsonCodec.instance
    }
    public static binCodec(): Command_ListArtifacts_UEBACodec {
        return Command_ListArtifacts_UEBACodec.instance
    }
}

export class Command_ListArtifacts_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_ListArtifacts): unknown {
        if (this !== Command_ListArtifacts_JsonCodec.lazyInstance.value) {
          return Command_ListArtifacts_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": CatalogueQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_ListArtifacts {
        if (this !== Command_ListArtifacts_JsonCodec .lazyInstance.value) {
            return Command_ListArtifacts_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_ListArtifacts (
            CatalogueQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_ListArtifacts_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_ListArtifacts_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListArtifacts'
    public baboonTypeIdentifier() {
        return Command_ListArtifacts_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ListArtifacts_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_ListArtifacts_JsonCodec())
    public static get instance(): Command_ListArtifacts_JsonCodec {
        return Command_ListArtifacts_JsonCodec.lazyInstance.value
    }
}

export class Command_ListArtifacts_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_ListArtifacts, writer: BaboonBinWriter): void {
        if (this !== Command_ListArtifacts_UEBACodec.lazyInstance.value) {
            Command_ListArtifacts_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                CatalogueQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            CatalogueQuery_UEBACodec.instance.encode(ctx, value.query, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_ListArtifacts {
        if (this !== Command_ListArtifacts_UEBACodec .lazyInstance.value) {
            return Command_ListArtifacts_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = CatalogueQuery_UEBACodec.instance.decode(ctx, reader);
        return new Command_ListArtifacts(
            query,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_ListArtifacts_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_ListArtifacts_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListArtifacts'
    public baboonTypeIdentifier() {
        return Command_ListArtifacts_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ListArtifacts_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_ListArtifacts_UEBACodec())
    public static get instance(): Command_ListArtifacts_UEBACodec {
        return Command_ListArtifacts_UEBACodec.lazyInstance.value
    }
}

export class Command_InitUpload implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#InitUpload' as const;
    private readonly _name: string;
    private readonly _kind: ArtifactKind;
    private readonly _visibility: Visibility;
    private readonly _expiresInSeconds: number | undefined;
    private readonly _files: Array<ManifestEntry>;
    private readonly _tags: Array<string>;
    private readonly _hostname: string | undefined;
    private readonly _projectPath: string | undefined;

    constructor(name: string, kind: ArtifactKind, visibility: Visibility, expiresInSeconds: number | undefined, files: Array<ManifestEntry>, tags: Array<string>, hostname: string | undefined, projectPath: string | undefined) {
        this._name = name
        this._kind = kind
        this._visibility = visibility
        this._expiresInSeconds = expiresInSeconds
        this._files = files
        this._tags = tags
        this._hostname = hostname
        this._projectPath = projectPath
    }

    public get name(): string {
        return this._name;
    }
    public get kind(): ArtifactKind {
        return this._kind;
    }
    public get visibility(): Visibility {
        return this._visibility;
    }
    public get expiresInSeconds(): number | undefined {
        return this._expiresInSeconds;
    }
    public get files(): Array<ManifestEntry> {
        return this._files;
    }
    public get tags(): Array<string> {
        return this._tags;
    }
    public get hostname(): string | undefined {
        return this._hostname;
    }
    public get projectPath(): string | undefined {
        return this._projectPath;
    }

    public toJSON(): Record<string, unknown> {
        return {
            name: this._name,
            kind: this._kind,
            visibility: this._visibility,
            expiresInSeconds: this._expiresInSeconds !== undefined ? this._expiresInSeconds : undefined,
            files: this._files,
            tags: this._tags,
            hostname: this._hostname !== undefined ? this._hostname : undefined,
            projectPath: this._projectPath !== undefined ? this._projectPath : undefined
        };
    }

    public with(overrides: {name?: string; kind?: ArtifactKind; visibility?: Visibility; expiresInSeconds?: number | undefined; files?: Array<ManifestEntry>; tags?: Array<string>; hostname?: string | undefined; projectPath?: string | undefined}): Command_InitUpload {
        return new Command_InitUpload(
            'name' in overrides ? overrides.name! : this._name,
            'kind' in overrides ? overrides.kind! : this._kind,
            'visibility' in overrides ? overrides.visibility! : this._visibility,
            'expiresInSeconds' in overrides ? overrides.expiresInSeconds! : this._expiresInSeconds,
            'files' in overrides ? overrides.files! : this._files,
            'tags' in overrides ? overrides.tags! : this._tags,
            'hostname' in overrides ? overrides.hostname! : this._hostname,
            'projectPath' in overrides ? overrides.projectPath! : this._projectPath
        );
    }

    public static fromPlain(obj: {name: string; kind: ArtifactKind; visibility: Visibility; expiresInSeconds: number | undefined; files: Array<ManifestEntry>; tags: Array<string>; hostname: string | undefined; projectPath: string | undefined}): Command_InitUpload {
        return new Command_InitUpload(
            obj.name,
            obj.kind,
            obj.visibility,
            obj.expiresInSeconds,
            obj.files,
            obj.tags,
            obj.hostname,
            obj.projectPath
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_InitUpload.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_InitUpload.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#InitUpload'
    public baboonTypeIdentifier() {
        return Command_InitUpload.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_InitUpload.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_InitUpload.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_InitUpload.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_InitUpload.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_InitUpload_JsonCodec {
        return Command_InitUpload_JsonCodec.instance
    }
    public static binCodec(): Command_InitUpload_UEBACodec {
        return Command_InitUpload_UEBACodec.instance
    }
}

export class Command_InitUpload_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_InitUpload): unknown {
        if (this !== Command_InitUpload_JsonCodec.lazyInstance.value) {
          return Command_InitUpload_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
            "kind": ArtifactKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.kind),
            "visibility": Visibility_JsonCodec.instance.encode(BaboonCodecContext.Default, value.visibility),
            "expiresInSeconds": value.expiresInSeconds === undefined ? null : value.expiresInSeconds,
            "files": Array.from(value.files).map(item => ManifestEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "tags": Array.from(value.tags),
            "hostname": value.hostname === undefined ? null : value.hostname,
            "projectPath": value.projectPath === undefined ? null : value.projectPath,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_InitUpload {
        if (this !== Command_InitUpload_JsonCodec .lazyInstance.value) {
            return Command_InitUpload_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_InitUpload (
            obj["name"] as string,
            ArtifactKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]),
            Visibility_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["visibility"]),
            obj["expiresInSeconds"] === undefined || obj["expiresInSeconds"] === null ? undefined : obj["expiresInSeconds"] === undefined || obj["expiresInSeconds"] === null ? undefined : BaboonJsonDecode.i32(obj["expiresInSeconds"]),
            (obj["files"] as unknown[]).map(item => ManifestEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["tags"] as unknown[]).map(item => item as string),
            obj["hostname"] === undefined || obj["hostname"] === null ? undefined : obj["hostname"] === undefined || obj["hostname"] === null ? undefined : obj["hostname"] as string,
            obj["projectPath"] === undefined || obj["projectPath"] === null ? undefined : obj["projectPath"] === undefined || obj["projectPath"] === null ? undefined : obj["projectPath"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_InitUpload_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_InitUpload_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#InitUpload'
    public baboonTypeIdentifier() {
        return Command_InitUpload_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_InitUpload_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_InitUpload_JsonCodec())
    public static get instance(): Command_InitUpload_JsonCodec {
        return Command_InitUpload_JsonCodec.lazyInstance.value
    }
}

export class Command_InitUpload_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_InitUpload, writer: BaboonBinWriter): void {
        if (this !== Command_InitUpload_UEBACodec.lazyInstance.value) {
            Command_InitUpload_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                ArtifactKind_UEBACodec.instance.encode(ctx, value.kind, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                Visibility_UEBACodec.instance.encode(ctx, value.visibility, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.expiresInSeconds === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.expiresInSeconds);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.files).length);
            for (const item of value.files) {
                ManifestEntry_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(buffer, item);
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
                if (value.hostname === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.hostname);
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
                if (value.projectPath === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.projectPath);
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
            BinTools.writeString(writer, value.name);
            ArtifactKind_UEBACodec.instance.encode(ctx, value.kind, writer);
            Visibility_UEBACodec.instance.encode(ctx, value.visibility, writer);
            if (value.expiresInSeconds === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.expiresInSeconds);
            }
            BinTools.writeI32(writer, Array.from(value.files).length);
            for (const item of value.files) {
                ManifestEntry_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(writer, item);
            }
            if (value.hostname === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.hostname);
            }
            if (value.projectPath === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.projectPath);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_InitUpload {
        if (this !== Command_InitUpload_UEBACodec .lazyInstance.value) {
            return Command_InitUpload_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        const kind = ArtifactKind_UEBACodec.instance.decode(ctx, reader);
        const visibility = Visibility_UEBACodec.instance.decode(ctx, reader);
        const expiresInSeconds = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const files = Array.from({ length: BinTools.readCount(reader) }, () => ManifestEntry_UEBACodec.instance.decode(ctx, reader));
        const tags = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const hostname = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const projectPath = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new Command_InitUpload(
            name,
            kind,
            visibility,
            expiresInSeconds,
            files,
            tags,
            hostname,
            projectPath,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_InitUpload_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_InitUpload_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#InitUpload'
    public baboonTypeIdentifier() {
        return Command_InitUpload_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_InitUpload_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_InitUpload_UEBACodec())
    public static get instance(): Command_InitUpload_UEBACodec {
        return Command_InitUpload_UEBACodec.lazyInstance.value
    }
}

export class Command_GetArtifact implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#GetArtifact' as const;
    private readonly _artifactId: string;

    constructor(artifactId: string) {
        this._artifactId = artifactId
    }

    public get artifactId(): string {
        return this._artifactId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId
        };
    }

    public with(overrides: {artifactId?: string}): Command_GetArtifact {
        return new Command_GetArtifact(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId
        );
    }

    public static fromPlain(obj: {artifactId: string}): Command_GetArtifact {
        return new Command_GetArtifact(
            obj.artifactId
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetArtifact.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetArtifact.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetArtifact'
    public baboonTypeIdentifier() {
        return Command_GetArtifact.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_GetArtifact.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_GetArtifact.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_GetArtifact.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetArtifact.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_GetArtifact_JsonCodec {
        return Command_GetArtifact_JsonCodec.instance
    }
    public static binCodec(): Command_GetArtifact_UEBACodec {
        return Command_GetArtifact_UEBACodec.instance
    }
}

export class Command_GetArtifact_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetArtifact): unknown {
        if (this !== Command_GetArtifact_JsonCodec.lazyInstance.value) {
          return Command_GetArtifact_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_GetArtifact {
        if (this !== Command_GetArtifact_JsonCodec .lazyInstance.value) {
            return Command_GetArtifact_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_GetArtifact (
            obj["artifactId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetArtifact_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetArtifact_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetArtifact'
    public baboonTypeIdentifier() {
        return Command_GetArtifact_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetArtifact_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetArtifact_JsonCodec())
    public static get instance(): Command_GetArtifact_JsonCodec {
        return Command_GetArtifact_JsonCodec.lazyInstance.value
    }
}

export class Command_GetArtifact_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetArtifact, writer: BaboonBinWriter): void {
        if (this !== Command_GetArtifact_UEBACodec.lazyInstance.value) {
            Command_GetArtifact_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_GetArtifact {
        if (this !== Command_GetArtifact_UEBACodec .lazyInstance.value) {
            return Command_GetArtifact_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_GetArtifact(
            artifactId,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetArtifact_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetArtifact_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetArtifact'
    public baboonTypeIdentifier() {
        return Command_GetArtifact_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetArtifact_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetArtifact_UEBACodec())
    public static get instance(): Command_GetArtifact_UEBACodec {
        return Command_GetArtifact_UEBACodec.lazyInstance.value
    }
}

export class Command_PatchArtifact implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#PatchArtifact' as const;
    private readonly _artifactId: string;
    private readonly _patch: ArtifactPatch;

    constructor(artifactId: string, patch: ArtifactPatch) {
        this._artifactId = artifactId
        this._patch = patch
    }

    public get artifactId(): string {
        return this._artifactId;
    }
    public get patch(): ArtifactPatch {
        return this._patch;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId,
            patch: this._patch
        };
    }

    public with(overrides: {artifactId?: string; patch?: ArtifactPatch}): Command_PatchArtifact {
        return new Command_PatchArtifact(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId,
            'patch' in overrides ? overrides.patch! : this._patch
        );
    }

    public static fromPlain(obj: {artifactId: string; patch: ArtifactPatch}): Command_PatchArtifact {
        return new Command_PatchArtifact(
            obj.artifactId,
            obj.patch
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_PatchArtifact.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_PatchArtifact.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PatchArtifact'
    public baboonTypeIdentifier() {
        return Command_PatchArtifact.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_PatchArtifact.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_PatchArtifact.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_PatchArtifact.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_PatchArtifact.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_PatchArtifact_JsonCodec {
        return Command_PatchArtifact_JsonCodec.instance
    }
    public static binCodec(): Command_PatchArtifact_UEBACodec {
        return Command_PatchArtifact_UEBACodec.instance
    }
}

export class Command_PatchArtifact_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_PatchArtifact): unknown {
        if (this !== Command_PatchArtifact_JsonCodec.lazyInstance.value) {
          return Command_PatchArtifact_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
            "patch": ArtifactPatch_JsonCodec.instance.encode(BaboonCodecContext.Default, value.patch),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_PatchArtifact {
        if (this !== Command_PatchArtifact_JsonCodec .lazyInstance.value) {
            return Command_PatchArtifact_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_PatchArtifact (
            obj["artifactId"] as string,
            ArtifactPatch_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["patch"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_PatchArtifact_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_PatchArtifact_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PatchArtifact'
    public baboonTypeIdentifier() {
        return Command_PatchArtifact_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_PatchArtifact_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_PatchArtifact_JsonCodec())
    public static get instance(): Command_PatchArtifact_JsonCodec {
        return Command_PatchArtifact_JsonCodec.lazyInstance.value
    }
}

export class Command_PatchArtifact_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_PatchArtifact, writer: BaboonBinWriter): void {
        if (this !== Command_PatchArtifact_UEBACodec.lazyInstance.value) {
            Command_PatchArtifact_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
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
                ArtifactPatch_UEBACodec.instance.encode(ctx, value.patch, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
            ArtifactPatch_UEBACodec.instance.encode(ctx, value.patch, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_PatchArtifact {
        if (this !== Command_PatchArtifact_UEBACodec .lazyInstance.value) {
            return Command_PatchArtifact_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const patch = ArtifactPatch_UEBACodec.instance.decode(ctx, reader);
        return new Command_PatchArtifact(
            artifactId,
            patch,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_PatchArtifact_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_PatchArtifact_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PatchArtifact'
    public baboonTypeIdentifier() {
        return Command_PatchArtifact_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_PatchArtifact_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_PatchArtifact_UEBACodec())
    public static get instance(): Command_PatchArtifact_UEBACodec {
        return Command_PatchArtifact_UEBACodec.lazyInstance.value
    }
}

export class Command_DeleteArtifact implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#DeleteArtifact' as const;
    private readonly _artifactId: string;

    constructor(artifactId: string) {
        this._artifactId = artifactId
    }

    public get artifactId(): string {
        return this._artifactId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId
        };
    }

    public with(overrides: {artifactId?: string}): Command_DeleteArtifact {
        return new Command_DeleteArtifact(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId
        );
    }

    public static fromPlain(obj: {artifactId: string}): Command_DeleteArtifact {
        return new Command_DeleteArtifact(
            obj.artifactId
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_DeleteArtifact.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_DeleteArtifact.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#DeleteArtifact'
    public baboonTypeIdentifier() {
        return Command_DeleteArtifact.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_DeleteArtifact.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_DeleteArtifact.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_DeleteArtifact.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_DeleteArtifact.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_DeleteArtifact_JsonCodec {
        return Command_DeleteArtifact_JsonCodec.instance
    }
    public static binCodec(): Command_DeleteArtifact_UEBACodec {
        return Command_DeleteArtifact_UEBACodec.instance
    }
}

export class Command_DeleteArtifact_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_DeleteArtifact): unknown {
        if (this !== Command_DeleteArtifact_JsonCodec.lazyInstance.value) {
          return Command_DeleteArtifact_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_DeleteArtifact {
        if (this !== Command_DeleteArtifact_JsonCodec .lazyInstance.value) {
            return Command_DeleteArtifact_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_DeleteArtifact (
            obj["artifactId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_DeleteArtifact_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_DeleteArtifact_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#DeleteArtifact'
    public baboonTypeIdentifier() {
        return Command_DeleteArtifact_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_DeleteArtifact_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_DeleteArtifact_JsonCodec())
    public static get instance(): Command_DeleteArtifact_JsonCodec {
        return Command_DeleteArtifact_JsonCodec.lazyInstance.value
    }
}

export class Command_DeleteArtifact_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_DeleteArtifact, writer: BaboonBinWriter): void {
        if (this !== Command_DeleteArtifact_UEBACodec.lazyInstance.value) {
            Command_DeleteArtifact_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_DeleteArtifact {
        if (this !== Command_DeleteArtifact_UEBACodec .lazyInstance.value) {
            return Command_DeleteArtifact_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_DeleteArtifact(
            artifactId,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_DeleteArtifact_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_DeleteArtifact_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#DeleteArtifact'
    public baboonTypeIdentifier() {
        return Command_DeleteArtifact_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_DeleteArtifact_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_DeleteArtifact_UEBACodec())
    public static get instance(): Command_DeleteArtifact_UEBACodec {
        return Command_DeleteArtifact_UEBACodec.lazyInstance.value
    }
}

export class Command_RotateExternalPassword implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#RotateExternalPassword' as const;
    private readonly _artifactId: string;

    constructor(artifactId: string) {
        this._artifactId = artifactId
    }

    public get artifactId(): string {
        return this._artifactId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId
        };
    }

    public with(overrides: {artifactId?: string}): Command_RotateExternalPassword {
        return new Command_RotateExternalPassword(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId
        );
    }

    public static fromPlain(obj: {artifactId: string}): Command_RotateExternalPassword {
        return new Command_RotateExternalPassword(
            obj.artifactId
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_RotateExternalPassword.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_RotateExternalPassword.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#RotateExternalPassword'
    public baboonTypeIdentifier() {
        return Command_RotateExternalPassword.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_RotateExternalPassword.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_RotateExternalPassword.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_RotateExternalPassword.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_RotateExternalPassword.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_RotateExternalPassword_JsonCodec {
        return Command_RotateExternalPassword_JsonCodec.instance
    }
    public static binCodec(): Command_RotateExternalPassword_UEBACodec {
        return Command_RotateExternalPassword_UEBACodec.instance
    }
}

export class Command_RotateExternalPassword_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_RotateExternalPassword): unknown {
        if (this !== Command_RotateExternalPassword_JsonCodec.lazyInstance.value) {
          return Command_RotateExternalPassword_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_RotateExternalPassword {
        if (this !== Command_RotateExternalPassword_JsonCodec .lazyInstance.value) {
            return Command_RotateExternalPassword_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_RotateExternalPassword (
            obj["artifactId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_RotateExternalPassword_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_RotateExternalPassword_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#RotateExternalPassword'
    public baboonTypeIdentifier() {
        return Command_RotateExternalPassword_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_RotateExternalPassword_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_RotateExternalPassword_JsonCodec())
    public static get instance(): Command_RotateExternalPassword_JsonCodec {
        return Command_RotateExternalPassword_JsonCodec.lazyInstance.value
    }
}

export class Command_RotateExternalPassword_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_RotateExternalPassword, writer: BaboonBinWriter): void {
        if (this !== Command_RotateExternalPassword_UEBACodec.lazyInstance.value) {
            Command_RotateExternalPassword_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_RotateExternalPassword {
        if (this !== Command_RotateExternalPassword_UEBACodec .lazyInstance.value) {
            return Command_RotateExternalPassword_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_RotateExternalPassword(
            artifactId,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_RotateExternalPassword_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_RotateExternalPassword_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#RotateExternalPassword'
    public baboonTypeIdentifier() {
        return Command_RotateExternalPassword_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_RotateExternalPassword_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_RotateExternalPassword_UEBACodec())
    public static get instance(): Command_RotateExternalPassword_UEBACodec {
        return Command_RotateExternalPassword_UEBACodec.lazyInstance.value
    }
}

export class Command_GetExternalPassword implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#GetExternalPassword' as const;
    private readonly _artifactId: string;

    constructor(artifactId: string) {
        this._artifactId = artifactId
    }

    public get artifactId(): string {
        return this._artifactId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId
        };
    }

    public with(overrides: {artifactId?: string}): Command_GetExternalPassword {
        return new Command_GetExternalPassword(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId
        );
    }

    public static fromPlain(obj: {artifactId: string}): Command_GetExternalPassword {
        return new Command_GetExternalPassword(
            obj.artifactId
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetExternalPassword.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetExternalPassword.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetExternalPassword'
    public baboonTypeIdentifier() {
        return Command_GetExternalPassword.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_GetExternalPassword.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_GetExternalPassword.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_GetExternalPassword.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetExternalPassword.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_GetExternalPassword_JsonCodec {
        return Command_GetExternalPassword_JsonCodec.instance
    }
    public static binCodec(): Command_GetExternalPassword_UEBACodec {
        return Command_GetExternalPassword_UEBACodec.instance
    }
}

export class Command_GetExternalPassword_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetExternalPassword): unknown {
        if (this !== Command_GetExternalPassword_JsonCodec.lazyInstance.value) {
          return Command_GetExternalPassword_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_GetExternalPassword {
        if (this !== Command_GetExternalPassword_JsonCodec .lazyInstance.value) {
            return Command_GetExternalPassword_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_GetExternalPassword (
            obj["artifactId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetExternalPassword_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetExternalPassword_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetExternalPassword'
    public baboonTypeIdentifier() {
        return Command_GetExternalPassword_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetExternalPassword_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetExternalPassword_JsonCodec())
    public static get instance(): Command_GetExternalPassword_JsonCodec {
        return Command_GetExternalPassword_JsonCodec.lazyInstance.value
    }
}

export class Command_GetExternalPassword_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetExternalPassword, writer: BaboonBinWriter): void {
        if (this !== Command_GetExternalPassword_UEBACodec.lazyInstance.value) {
            Command_GetExternalPassword_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_GetExternalPassword {
        if (this !== Command_GetExternalPassword_UEBACodec .lazyInstance.value) {
            return Command_GetExternalPassword_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_GetExternalPassword(
            artifactId,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetExternalPassword_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetExternalPassword_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetExternalPassword'
    public baboonTypeIdentifier() {
        return Command_GetExternalPassword_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetExternalPassword_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetExternalPassword_UEBACodec())
    public static get instance(): Command_GetExternalPassword_UEBACodec {
        return Command_GetExternalPassword_UEBACodec.lazyInstance.value
    }
}

export class Command_GetManifest implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#GetManifest' as const;
    private readonly _artifactId: string;

    constructor(artifactId: string) {
        this._artifactId = artifactId
    }

    public get artifactId(): string {
        return this._artifactId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId
        };
    }

    public with(overrides: {artifactId?: string}): Command_GetManifest {
        return new Command_GetManifest(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId
        );
    }

    public static fromPlain(obj: {artifactId: string}): Command_GetManifest {
        return new Command_GetManifest(
            obj.artifactId
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetManifest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetManifest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetManifest'
    public baboonTypeIdentifier() {
        return Command_GetManifest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_GetManifest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_GetManifest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_GetManifest.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetManifest.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_GetManifest_JsonCodec {
        return Command_GetManifest_JsonCodec.instance
    }
    public static binCodec(): Command_GetManifest_UEBACodec {
        return Command_GetManifest_UEBACodec.instance
    }
}

export class Command_GetManifest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetManifest): unknown {
        if (this !== Command_GetManifest_JsonCodec.lazyInstance.value) {
          return Command_GetManifest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_GetManifest {
        if (this !== Command_GetManifest_JsonCodec .lazyInstance.value) {
            return Command_GetManifest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_GetManifest (
            obj["artifactId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetManifest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetManifest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetManifest'
    public baboonTypeIdentifier() {
        return Command_GetManifest_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetManifest_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetManifest_JsonCodec())
    public static get instance(): Command_GetManifest_JsonCodec {
        return Command_GetManifest_JsonCodec.lazyInstance.value
    }
}

export class Command_GetManifest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetManifest, writer: BaboonBinWriter): void {
        if (this !== Command_GetManifest_UEBACodec.lazyInstance.value) {
            Command_GetManifest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_GetManifest {
        if (this !== Command_GetManifest_UEBACodec .lazyInstance.value) {
            return Command_GetManifest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_GetManifest(
            artifactId,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetManifest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetManifest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetManifest'
    public baboonTypeIdentifier() {
        return Command_GetManifest_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetManifest_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetManifest_UEBACodec())
    public static get instance(): Command_GetManifest_UEBACodec {
        return Command_GetManifest_UEBACodec.lazyInstance.value
    }
}

export class Command_GetUploadStatus implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#GetUploadStatus' as const;
    private readonly _artifactId: string;

    constructor(artifactId: string) {
        this._artifactId = artifactId
    }

    public get artifactId(): string {
        return this._artifactId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId
        };
    }

    public with(overrides: {artifactId?: string}): Command_GetUploadStatus {
        return new Command_GetUploadStatus(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId
        );
    }

    public static fromPlain(obj: {artifactId: string}): Command_GetUploadStatus {
        return new Command_GetUploadStatus(
            obj.artifactId
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetUploadStatus.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetUploadStatus.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetUploadStatus'
    public baboonTypeIdentifier() {
        return Command_GetUploadStatus.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_GetUploadStatus.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_GetUploadStatus.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_GetUploadStatus.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetUploadStatus.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_GetUploadStatus_JsonCodec {
        return Command_GetUploadStatus_JsonCodec.instance
    }
    public static binCodec(): Command_GetUploadStatus_UEBACodec {
        return Command_GetUploadStatus_UEBACodec.instance
    }
}

export class Command_GetUploadStatus_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetUploadStatus): unknown {
        if (this !== Command_GetUploadStatus_JsonCodec.lazyInstance.value) {
          return Command_GetUploadStatus_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_GetUploadStatus {
        if (this !== Command_GetUploadStatus_JsonCodec .lazyInstance.value) {
            return Command_GetUploadStatus_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_GetUploadStatus (
            obj["artifactId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetUploadStatus_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetUploadStatus_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetUploadStatus'
    public baboonTypeIdentifier() {
        return Command_GetUploadStatus_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetUploadStatus_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetUploadStatus_JsonCodec())
    public static get instance(): Command_GetUploadStatus_JsonCodec {
        return Command_GetUploadStatus_JsonCodec.lazyInstance.value
    }
}

export class Command_GetUploadStatus_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetUploadStatus, writer: BaboonBinWriter): void {
        if (this !== Command_GetUploadStatus_UEBACodec.lazyInstance.value) {
            Command_GetUploadStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_GetUploadStatus {
        if (this !== Command_GetUploadStatus_UEBACodec .lazyInstance.value) {
            return Command_GetUploadStatus_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_GetUploadStatus(
            artifactId,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetUploadStatus_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetUploadStatus_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetUploadStatus'
    public baboonTypeIdentifier() {
        return Command_GetUploadStatus_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetUploadStatus_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetUploadStatus_UEBACodec())
    public static get instance(): Command_GetUploadStatus_UEBACodec {
        return Command_GetUploadStatus_UEBACodec.lazyInstance.value
    }
}

export class Command_FinishUpload implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#FinishUpload' as const;
    private readonly _artifactId: string;

    constructor(artifactId: string) {
        this._artifactId = artifactId
    }

    public get artifactId(): string {
        return this._artifactId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId
        };
    }

    public with(overrides: {artifactId?: string}): Command_FinishUpload {
        return new Command_FinishUpload(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId
        );
    }

    public static fromPlain(obj: {artifactId: string}): Command_FinishUpload {
        return new Command_FinishUpload(
            obj.artifactId
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_FinishUpload.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_FinishUpload.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#FinishUpload'
    public baboonTypeIdentifier() {
        return Command_FinishUpload.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_FinishUpload.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_FinishUpload.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_FinishUpload.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_FinishUpload.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_FinishUpload_JsonCodec {
        return Command_FinishUpload_JsonCodec.instance
    }
    public static binCodec(): Command_FinishUpload_UEBACodec {
        return Command_FinishUpload_UEBACodec.instance
    }
}

export class Command_FinishUpload_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_FinishUpload): unknown {
        if (this !== Command_FinishUpload_JsonCodec.lazyInstance.value) {
          return Command_FinishUpload_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_FinishUpload {
        if (this !== Command_FinishUpload_JsonCodec .lazyInstance.value) {
            return Command_FinishUpload_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_FinishUpload (
            obj["artifactId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_FinishUpload_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_FinishUpload_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#FinishUpload'
    public baboonTypeIdentifier() {
        return Command_FinishUpload_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_FinishUpload_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_FinishUpload_JsonCodec())
    public static get instance(): Command_FinishUpload_JsonCodec {
        return Command_FinishUpload_JsonCodec.lazyInstance.value
    }
}

export class Command_FinishUpload_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_FinishUpload, writer: BaboonBinWriter): void {
        if (this !== Command_FinishUpload_UEBACodec.lazyInstance.value) {
            Command_FinishUpload_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_FinishUpload {
        if (this !== Command_FinishUpload_UEBACodec .lazyInstance.value) {
            return Command_FinishUpload_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_FinishUpload(
            artifactId,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_FinishUpload_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_FinishUpload_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#FinishUpload'
    public baboonTypeIdentifier() {
        return Command_FinishUpload_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_FinishUpload_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_FinishUpload_UEBACodec())
    public static get instance(): Command_FinishUpload_UEBACodec {
        return Command_FinishUpload_UEBACodec.lazyInstance.value
    }
}

export class Command_CreateGrant implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#CreateGrant' as const;
    private readonly _artifactId: string;

    constructor(artifactId: string) {
        this._artifactId = artifactId
    }

    public get artifactId(): string {
        return this._artifactId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId
        };
    }

    public with(overrides: {artifactId?: string}): Command_CreateGrant {
        return new Command_CreateGrant(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId
        );
    }

    public static fromPlain(obj: {artifactId: string}): Command_CreateGrant {
        return new Command_CreateGrant(
            obj.artifactId
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_CreateGrant.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_CreateGrant.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#CreateGrant'
    public baboonTypeIdentifier() {
        return Command_CreateGrant.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_CreateGrant.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_CreateGrant.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_CreateGrant.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_CreateGrant.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_CreateGrant_JsonCodec {
        return Command_CreateGrant_JsonCodec.instance
    }
    public static binCodec(): Command_CreateGrant_UEBACodec {
        return Command_CreateGrant_UEBACodec.instance
    }
}

export class Command_CreateGrant_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_CreateGrant): unknown {
        if (this !== Command_CreateGrant_JsonCodec.lazyInstance.value) {
          return Command_CreateGrant_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_CreateGrant {
        if (this !== Command_CreateGrant_JsonCodec .lazyInstance.value) {
            return Command_CreateGrant_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_CreateGrant (
            obj["artifactId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_CreateGrant_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_CreateGrant_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#CreateGrant'
    public baboonTypeIdentifier() {
        return Command_CreateGrant_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_CreateGrant_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_CreateGrant_JsonCodec())
    public static get instance(): Command_CreateGrant_JsonCodec {
        return Command_CreateGrant_JsonCodec.lazyInstance.value
    }
}

export class Command_CreateGrant_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_CreateGrant, writer: BaboonBinWriter): void {
        if (this !== Command_CreateGrant_UEBACodec.lazyInstance.value) {
            Command_CreateGrant_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_CreateGrant {
        if (this !== Command_CreateGrant_UEBACodec .lazyInstance.value) {
            return Command_CreateGrant_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_CreateGrant(
            artifactId,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_CreateGrant_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_CreateGrant_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#CreateGrant'
    public baboonTypeIdentifier() {
        return Command_CreateGrant_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_CreateGrant_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_CreateGrant_UEBACodec())
    public static get instance(): Command_CreateGrant_UEBACodec {
        return Command_CreateGrant_UEBACodec.lazyInstance.value
    }
}

export class Command_Search implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#Search' as const;
    private readonly _query: SearchQuery;

    constructor(query: SearchQuery) {
        this._query = query
    }

    public get query(): SearchQuery {
        return this._query;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query
        };
    }

    public with(overrides: {query?: SearchQuery}): Command_Search {
        return new Command_Search(
            'query' in overrides ? overrides.query! : this._query
        );
    }

    public static fromPlain(obj: {query: SearchQuery}): Command_Search {
        return new Command_Search(
            obj.query
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Search.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Search.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Search'
    public baboonTypeIdentifier() {
        return Command_Search.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_Search.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_Search.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_Search.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Search.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_Search_JsonCodec {
        return Command_Search_JsonCodec.instance
    }
    public static binCodec(): Command_Search_UEBACodec {
        return Command_Search_UEBACodec.instance
    }
}

export class Command_Search_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_Search): unknown {
        if (this !== Command_Search_JsonCodec.lazyInstance.value) {
          return Command_Search_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": SearchQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_Search {
        if (this !== Command_Search_JsonCodec .lazyInstance.value) {
            return Command_Search_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_Search (
            SearchQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Search_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Search_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Search'
    public baboonTypeIdentifier() {
        return Command_Search_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Search_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Search_JsonCodec())
    public static get instance(): Command_Search_JsonCodec {
        return Command_Search_JsonCodec.lazyInstance.value
    }
}

export class Command_Search_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_Search, writer: BaboonBinWriter): void {
        if (this !== Command_Search_UEBACodec.lazyInstance.value) {
            Command_Search_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SearchQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            SearchQuery_UEBACodec.instance.encode(ctx, value.query, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_Search {
        if (this !== Command_Search_UEBACodec .lazyInstance.value) {
            return Command_Search_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = SearchQuery_UEBACodec.instance.decode(ctx, reader);
        return new Command_Search(
            query,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_Search_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_Search_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Search'
    public baboonTypeIdentifier() {
        return Command_Search_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Search_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Search_UEBACodec())
    public static get instance(): Command_Search_UEBACodec {
        return Command_Search_UEBACodec.lazyInstance.value
    }
}

export class Command_GetValues implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#GetValues' as const;
    private readonly _artifactId: string;

    constructor(artifactId: string) {
        this._artifactId = artifactId
    }

    public get artifactId(): string {
        return this._artifactId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId
        };
    }

    public with(overrides: {artifactId?: string}): Command_GetValues {
        return new Command_GetValues(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId
        );
    }

    public static fromPlain(obj: {artifactId: string}): Command_GetValues {
        return new Command_GetValues(
            obj.artifactId
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetValues.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetValues.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetValues'
    public baboonTypeIdentifier() {
        return Command_GetValues.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_GetValues.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_GetValues.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_GetValues.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetValues.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_GetValues_JsonCodec {
        return Command_GetValues_JsonCodec.instance
    }
    public static binCodec(): Command_GetValues_UEBACodec {
        return Command_GetValues_UEBACodec.instance
    }
}

export class Command_GetValues_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetValues): unknown {
        if (this !== Command_GetValues_JsonCodec.lazyInstance.value) {
          return Command_GetValues_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_GetValues {
        if (this !== Command_GetValues_JsonCodec .lazyInstance.value) {
            return Command_GetValues_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_GetValues (
            obj["artifactId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetValues_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetValues_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetValues'
    public baboonTypeIdentifier() {
        return Command_GetValues_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetValues_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetValues_JsonCodec())
    public static get instance(): Command_GetValues_JsonCodec {
        return Command_GetValues_JsonCodec.lazyInstance.value
    }
}

export class Command_GetValues_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_GetValues, writer: BaboonBinWriter): void {
        if (this !== Command_GetValues_UEBACodec.lazyInstance.value) {
            Command_GetValues_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_GetValues {
        if (this !== Command_GetValues_UEBACodec .lazyInstance.value) {
            return Command_GetValues_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_GetValues(
            artifactId,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_GetValues_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_GetValues_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetValues'
    public baboonTypeIdentifier() {
        return Command_GetValues_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_GetValues_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_GetValues_UEBACodec())
    public static get instance(): Command_GetValues_UEBACodec {
        return Command_GetValues_UEBACodec.lazyInstance.value
    }
}

export class Command_PutValues implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#PutValues' as const;
    private readonly _artifactId: string;
    private readonly _change: ValueChange;

    constructor(artifactId: string, change: ValueChange) {
        this._artifactId = artifactId
        this._change = change
    }

    public get artifactId(): string {
        return this._artifactId;
    }
    public get change(): ValueChange {
        return this._change;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId,
            change: this._change
        };
    }

    public with(overrides: {artifactId?: string; change?: ValueChange}): Command_PutValues {
        return new Command_PutValues(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId,
            'change' in overrides ? overrides.change! : this._change
        );
    }

    public static fromPlain(obj: {artifactId: string; change: ValueChange}): Command_PutValues {
        return new Command_PutValues(
            obj.artifactId,
            obj.change
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_PutValues.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_PutValues.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PutValues'
    public baboonTypeIdentifier() {
        return Command_PutValues.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_PutValues.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_PutValues.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_PutValues.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_PutValues.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_PutValues_JsonCodec {
        return Command_PutValues_JsonCodec.instance
    }
    public static binCodec(): Command_PutValues_UEBACodec {
        return Command_PutValues_UEBACodec.instance
    }
}

export class Command_PutValues_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_PutValues): unknown {
        if (this !== Command_PutValues_JsonCodec.lazyInstance.value) {
          return Command_PutValues_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
            "change": ValueChange_JsonCodec.instance.encode(BaboonCodecContext.Default, value.change),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_PutValues {
        if (this !== Command_PutValues_JsonCodec .lazyInstance.value) {
            return Command_PutValues_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_PutValues (
            obj["artifactId"] as string,
            ValueChange_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["change"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_PutValues_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_PutValues_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PutValues'
    public baboonTypeIdentifier() {
        return Command_PutValues_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_PutValues_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_PutValues_JsonCodec())
    public static get instance(): Command_PutValues_JsonCodec {
        return Command_PutValues_JsonCodec.lazyInstance.value
    }
}

export class Command_PutValues_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_PutValues, writer: BaboonBinWriter): void {
        if (this !== Command_PutValues_UEBACodec.lazyInstance.value) {
            Command_PutValues_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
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
                ValueChange_UEBACodec.instance.encode(ctx, value.change, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
            ValueChange_UEBACodec.instance.encode(ctx, value.change, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_PutValues {
        if (this !== Command_PutValues_UEBACodec .lazyInstance.value) {
            return Command_PutValues_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const change = ValueChange_UEBACodec.instance.decode(ctx, reader);
        return new Command_PutValues(
            artifactId,
            change,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_PutValues_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_PutValues_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PutValues'
    public baboonTypeIdentifier() {
        return Command_PutValues_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_PutValues_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_PutValues_UEBACodec())
    public static get instance(): Command_PutValues_UEBACodec {
        return Command_PutValues_UEBACodec.lazyInstance.value
    }
}

export class Command_SetEditable implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#SetEditable' as const;
    private readonly _artifactId: string;
    private readonly _editable: boolean;

    constructor(artifactId: string, editable: boolean) {
        this._artifactId = artifactId
        this._editable = editable
    }

    public get artifactId(): string {
        return this._artifactId;
    }
    public get editable(): boolean {
        return this._editable;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId,
            editable: this._editable
        };
    }

    public with(overrides: {artifactId?: string; editable?: boolean}): Command_SetEditable {
        return new Command_SetEditable(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId,
            'editable' in overrides ? overrides.editable! : this._editable
        );
    }

    public static fromPlain(obj: {artifactId: string; editable: boolean}): Command_SetEditable {
        return new Command_SetEditable(
            obj.artifactId,
            obj.editable
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_SetEditable.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_SetEditable.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#SetEditable'
    public baboonTypeIdentifier() {
        return Command_SetEditable.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_SetEditable.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_SetEditable.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_SetEditable.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_SetEditable.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_SetEditable_JsonCodec {
        return Command_SetEditable_JsonCodec.instance
    }
    public static binCodec(): Command_SetEditable_UEBACodec {
        return Command_SetEditable_UEBACodec.instance
    }
}

export class Command_SetEditable_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_SetEditable): unknown {
        if (this !== Command_SetEditable_JsonCodec.lazyInstance.value) {
          return Command_SetEditable_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
            "editable": value.editable,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_SetEditable {
        if (this !== Command_SetEditable_JsonCodec .lazyInstance.value) {
            return Command_SetEditable_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_SetEditable (
            obj["artifactId"] as string,
            obj["editable"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_SetEditable_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_SetEditable_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#SetEditable'
    public baboonTypeIdentifier() {
        return Command_SetEditable_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_SetEditable_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_SetEditable_JsonCodec())
    public static get instance(): Command_SetEditable_JsonCodec {
        return Command_SetEditable_JsonCodec.lazyInstance.value
    }
}

export class Command_SetEditable_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_SetEditable, writer: BaboonBinWriter): void {
        if (this !== Command_SetEditable_UEBACodec.lazyInstance.value) {
            Command_SetEditable_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.editable);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
            BinTools.writeBool(writer, value.editable);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_SetEditable {
        if (this !== Command_SetEditable_UEBACodec .lazyInstance.value) {
            return Command_SetEditable_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const editable = BinTools.readBool(reader);
        return new Command_SetEditable(
            artifactId,
            editable,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_SetEditable_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_SetEditable_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#SetEditable'
    public baboonTypeIdentifier() {
        return Command_SetEditable_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_SetEditable_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_SetEditable_UEBACodec())
    public static get instance(): Command_SetEditable_UEBACodec {
        return Command_SetEditable_UEBACodec.lazyInstance.value
    }
}

export class Command_ListEdits implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#Command]#ListEdits' as const;
    private readonly _artifactId: string;
    private readonly _before: bigint | undefined;
    private readonly _limit: number;

    constructor(artifactId: string, before: bigint | undefined, limit: number) {
        this._artifactId = artifactId
        this._before = before
        this._limit = limit
    }

    public get artifactId(): string {
        return this._artifactId;
    }
    public get before(): bigint | undefined {
        return this._before;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId,
            before: this._before !== undefined ? this._before : undefined,
            limit: this._limit
        };
    }

    public with(overrides: {artifactId?: string; before?: bigint | undefined; limit?: number}): Command_ListEdits {
        return new Command_ListEdits(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId,
            'before' in overrides ? overrides.before! : this._before,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {artifactId: string; before: bigint | undefined; limit: number}): Command_ListEdits {
        return new Command_ListEdits(
            obj.artifactId,
            obj.before,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_ListEdits.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_ListEdits.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListEdits'
    public baboonTypeIdentifier() {
        return Command_ListEdits.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Command_ListEdits.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Command_ListEdits.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Command_ListEdits.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ListEdits.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_ListEdits_JsonCodec {
        return Command_ListEdits_JsonCodec.instance
    }
    public static binCodec(): Command_ListEdits_UEBACodec {
        return Command_ListEdits_UEBACodec.instance
    }
}

export class Command_ListEdits_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_ListEdits): unknown {
        if (this !== Command_ListEdits_JsonCodec.lazyInstance.value) {
          return Command_ListEdits_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
            "before": value.before === undefined ? null : value.before.toString(),
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_ListEdits {
        if (this !== Command_ListEdits_JsonCodec .lazyInstance.value) {
            return Command_ListEdits_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_ListEdits (
            obj["artifactId"] as string,
            obj["before"] === undefined || obj["before"] === null ? undefined : obj["before"] === undefined || obj["before"] === null ? undefined : BaboonJsonDecode.i64(obj["before"]),
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_ListEdits_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_ListEdits_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListEdits'
    public baboonTypeIdentifier() {
        return Command_ListEdits_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ListEdits_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_ListEdits_JsonCodec())
    public static get instance(): Command_ListEdits_JsonCodec {
        return Command_ListEdits_JsonCodec.lazyInstance.value
    }
}

export class Command_ListEdits_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_ListEdits, writer: BaboonBinWriter): void {
        if (this !== Command_ListEdits_UEBACodec.lazyInstance.value) {
            Command_ListEdits_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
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
                if (value.before === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.before);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
            if (value.before === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.before);
            }
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_ListEdits {
        if (this !== Command_ListEdits_UEBACodec .lazyInstance.value) {
            return Command_ListEdits_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const before = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const limit = BinTools.readI32(reader);
        return new Command_ListEdits(
            artifactId,
            before,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_ListEdits_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_ListEdits_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListEdits'
    public baboonTypeIdentifier() {
        return Command_ListEdits_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ListEdits_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_ListEdits_UEBACodec())
    public static get instance(): Command_ListEdits_UEBACodec {
        return Command_ListEdits_UEBACodec.lazyInstance.value
    }
}


export class Command_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command): unknown {
        if (this !== Command_JsonCodec.lazyInstance.value) {
          return Command_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof Command_Version) {
                return { "Version": Command_Version_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_GetCapabilities) {
                return { "GetCapabilities": Command_GetCapabilities_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_Login) {
                return { "Login": Command_Login_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_Logout) {
                return { "Logout": Command_Logout_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_Whoami) {
                return { "Whoami": Command_Whoami_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_ListArtifacts) {
                return { "ListArtifacts": Command_ListArtifacts_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_InitUpload) {
                return { "InitUpload": Command_InitUpload_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_GetArtifact) {
                return { "GetArtifact": Command_GetArtifact_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_PatchArtifact) {
                return { "PatchArtifact": Command_PatchArtifact_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_DeleteArtifact) {
                return { "DeleteArtifact": Command_DeleteArtifact_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_RotateExternalPassword) {
                return { "RotateExternalPassword": Command_RotateExternalPassword_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_GetExternalPassword) {
                return { "GetExternalPassword": Command_GetExternalPassword_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_GetManifest) {
                return { "GetManifest": Command_GetManifest_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_GetUploadStatus) {
                return { "GetUploadStatus": Command_GetUploadStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_FinishUpload) {
                return { "FinishUpload": Command_FinishUpload_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_CreateGrant) {
                return { "CreateGrant": Command_CreateGrant_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_Search) {
                return { "Search": Command_Search_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_GetValues) {
                return { "GetValues": Command_GetValues_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_PutValues) {
                return { "PutValues": Command_PutValues_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_SetEditable) {
                return { "SetEditable": Command_SetEditable_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_ListEdits) {
                return { "ListEdits": Command_ListEdits_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command {
        if (this !== Command_JsonCodec .lazyInstance.value) {
            return Command_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Version": return Command_Version_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetCapabilities": return Command_GetCapabilities_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Login": return Command_Login_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Logout": return Command_Logout_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Whoami": return Command_Whoami_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ListArtifacts": return Command_ListArtifacts_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "InitUpload": return Command_InitUpload_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetArtifact": return Command_GetArtifact_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "PatchArtifact": return Command_PatchArtifact_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "DeleteArtifact": return Command_DeleteArtifact_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "RotateExternalPassword": return Command_RotateExternalPassword_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetExternalPassword": return Command_GetExternalPassword_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetManifest": return Command_GetManifest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetUploadStatus": return Command_GetUploadStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "FinishUpload": return Command_FinishUpload_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "CreateGrant": return Command_CreateGrant_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Search": return Command_Search_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetValues": return Command_GetValues_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "PutValues": return Command_PutValues_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "SetEditable": return Command_SetEditable_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ListEdits": return Command_ListEdits_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Command'
    public baboonTypeIdentifier() {
        return Command_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_JsonCodec())
    public static get instance(): Command_JsonCodec {
        return Command_JsonCodec.lazyInstance.value
    }
}

export class Command_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command, writer: BaboonBinWriter): void {
        if (this !== Command_UEBACodec.lazyInstance.value) {
            Command_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof Command_Version) {
                BinTools.writeByte(writer, 0);
                Command_Version_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_GetCapabilities) {
                BinTools.writeByte(writer, 1);
                Command_GetCapabilities_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_Login) {
                BinTools.writeByte(writer, 2);
                Command_Login_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_Logout) {
                BinTools.writeByte(writer, 3);
                Command_Logout_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_Whoami) {
                BinTools.writeByte(writer, 4);
                Command_Whoami_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_ListArtifacts) {
                BinTools.writeByte(writer, 5);
                Command_ListArtifacts_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_InitUpload) {
                BinTools.writeByte(writer, 6);
                Command_InitUpload_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_GetArtifact) {
                BinTools.writeByte(writer, 7);
                Command_GetArtifact_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_PatchArtifact) {
                BinTools.writeByte(writer, 8);
                Command_PatchArtifact_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_DeleteArtifact) {
                BinTools.writeByte(writer, 9);
                Command_DeleteArtifact_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_RotateExternalPassword) {
                BinTools.writeByte(writer, 10);
                Command_RotateExternalPassword_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_GetExternalPassword) {
                BinTools.writeByte(writer, 11);
                Command_GetExternalPassword_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_GetManifest) {
                BinTools.writeByte(writer, 12);
                Command_GetManifest_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_GetUploadStatus) {
                BinTools.writeByte(writer, 13);
                Command_GetUploadStatus_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_FinishUpload) {
                BinTools.writeByte(writer, 14);
                Command_FinishUpload_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_CreateGrant) {
                BinTools.writeByte(writer, 15);
                Command_CreateGrant_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_Search) {
                BinTools.writeByte(writer, 16);
                Command_Search_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_GetValues) {
                BinTools.writeByte(writer, 17);
                Command_GetValues_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_PutValues) {
                BinTools.writeByte(writer, 18);
                Command_PutValues_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_SetEditable) {
                BinTools.writeByte(writer, 19);
                Command_SetEditable_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_ListEdits) {
                BinTools.writeByte(writer, 20);
                Command_ListEdits_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command {
        if (this !== Command_UEBACodec .lazyInstance.value) {
            return Command_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return Command_Version_UEBACodec.instance.decode(ctx, reader)
                case 1: return Command_GetCapabilities_UEBACodec.instance.decode(ctx, reader)
                case 2: return Command_Login_UEBACodec.instance.decode(ctx, reader)
                case 3: return Command_Logout_UEBACodec.instance.decode(ctx, reader)
                case 4: return Command_Whoami_UEBACodec.instance.decode(ctx, reader)
                case 5: return Command_ListArtifacts_UEBACodec.instance.decode(ctx, reader)
                case 6: return Command_InitUpload_UEBACodec.instance.decode(ctx, reader)
                case 7: return Command_GetArtifact_UEBACodec.instance.decode(ctx, reader)
                case 8: return Command_PatchArtifact_UEBACodec.instance.decode(ctx, reader)
                case 9: return Command_DeleteArtifact_UEBACodec.instance.decode(ctx, reader)
                case 10: return Command_RotateExternalPassword_UEBACodec.instance.decode(ctx, reader)
                case 11: return Command_GetExternalPassword_UEBACodec.instance.decode(ctx, reader)
                case 12: return Command_GetManifest_UEBACodec.instance.decode(ctx, reader)
                case 13: return Command_GetUploadStatus_UEBACodec.instance.decode(ctx, reader)
                case 14: return Command_FinishUpload_UEBACodec.instance.decode(ctx, reader)
                case 15: return Command_CreateGrant_UEBACodec.instance.decode(ctx, reader)
                case 16: return Command_Search_UEBACodec.instance.decode(ctx, reader)
                case 17: return Command_GetValues_UEBACodec.instance.decode(ctx, reader)
                case 18: return Command_PutValues_UEBACodec.instance.decode(ctx, reader)
                case 19: return Command_SetEditable_UEBACodec.instance.decode(ctx, reader)
                case 20: return Command_ListEdits_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Command_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Command_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Command'
    public baboonTypeIdentifier() {
        return Command_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_UEBACodec())
    public static get instance(): Command_UEBACodec {
        return Command_UEBACodec.lazyInstance.value
    }
}