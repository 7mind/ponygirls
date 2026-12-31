import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class IndexingProfile implements BaboonGeneratedLatest {
    private readonly _userId: string;
    private readonly _admin: boolean;
    private readonly _allowOptIn: boolean;
    private readonly _allowOptOut: boolean;
    private readonly _defaultEnabled: boolean;
    private readonly _enabled: boolean;
    private readonly _choice: string;
    private readonly _override: string;

    constructor(userId: string, admin: boolean, allowOptIn: boolean, allowOptOut: boolean, defaultEnabled: boolean, enabled: boolean, choice: string, override: string) {
        this._userId = userId
        this._admin = admin
        this._allowOptIn = allowOptIn
        this._allowOptOut = allowOptOut
        this._defaultEnabled = defaultEnabled
        this._enabled = enabled
        this._choice = choice
        this._override = override
    }

    public get userId(): string {
        return this._userId;
    }
    public get admin(): boolean {
        return this._admin;
    }
    public get allowOptIn(): boolean {
        return this._allowOptIn;
    }
    public get allowOptOut(): boolean {
        return this._allowOptOut;
    }
    public get defaultEnabled(): boolean {
        return this._defaultEnabled;
    }
    public get enabled(): boolean {
        return this._enabled;
    }
    public get choice(): string {
        return this._choice;
    }
    public get override(): string {
        return this._override;
    }

    public toJSON(): Record<string, unknown> {
        return {
            userId: this._userId,
            admin: this._admin,
            allowOptIn: this._allowOptIn,
            allowOptOut: this._allowOptOut,
            defaultEnabled: this._defaultEnabled,
            enabled: this._enabled,
            choice: this._choice,
            override: this._override
        };
    }

    public with(overrides: {userId?: string; admin?: boolean; allowOptIn?: boolean; allowOptOut?: boolean; defaultEnabled?: boolean; enabled?: boolean; choice?: string; override?: string}): IndexingProfile {
        return new IndexingProfile(
            'userId' in overrides ? overrides.userId! : this._userId,
            'admin' in overrides ? overrides.admin! : this._admin,
            'allowOptIn' in overrides ? overrides.allowOptIn! : this._allowOptIn,
            'allowOptOut' in overrides ? overrides.allowOptOut! : this._allowOptOut,
            'defaultEnabled' in overrides ? overrides.defaultEnabled! : this._defaultEnabled,
            'enabled' in overrides ? overrides.enabled! : this._enabled,
            'choice' in overrides ? overrides.choice! : this._choice,
            'override' in overrides ? overrides.override! : this._override
        );
    }

    public static fromPlain(obj: {userId: string; admin: boolean; allowOptIn: boolean; allowOptOut: boolean; defaultEnabled: boolean; enabled: boolean; choice: string; override: string}): IndexingProfile {
        return new IndexingProfile(
            obj.userId,
            obj.admin,
            obj.allowOptIn,
            obj.allowOptOut,
            obj.defaultEnabled,
            obj.enabled,
            obj.choice,
            obj.override
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexingProfile.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IndexingProfile.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IndexingProfile'
    public baboonTypeIdentifier() {
        return IndexingProfile.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return IndexingProfile.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return IndexingProfile.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return IndexingProfile.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingProfile_JsonCodec {
        return IndexingProfile_JsonCodec.instance
    }
    public static binCodec(): IndexingProfile_UEBACodec {
        return IndexingProfile_UEBACodec.instance
    }
}

export class IndexingProfile_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingProfile): unknown {
        if (this !== IndexingProfile_JsonCodec.lazyInstance.value) {
          return IndexingProfile_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "userId": value.userId,
            "admin": value.admin,
            "allowOptIn": value.allowOptIn,
            "allowOptOut": value.allowOptOut,
            "defaultEnabled": value.defaultEnabled,
            "enabled": value.enabled,
            "choice": value.choice,
            "override": value.override,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingProfile {
        if (this !== IndexingProfile_JsonCodec .lazyInstance.value) {
            return IndexingProfile_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingProfile (
            obj["userId"] as string,
            obj["admin"] as boolean,
            obj["allowOptIn"] as boolean,
            obj["allowOptOut"] as boolean,
            obj["defaultEnabled"] as boolean,
            obj["enabled"] as boolean,
            obj["choice"] as string,
            obj["override"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexingProfile_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IndexingProfile_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IndexingProfile'
    public baboonTypeIdentifier() {
        return IndexingProfile_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingProfile_JsonCodec())
    public static get instance(): IndexingProfile_JsonCodec {
        return IndexingProfile_JsonCodec.lazyInstance.value
    }
}

export class IndexingProfile_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingProfile, writer: BaboonBinWriter): void {
        if (this !== IndexingProfile_UEBACodec.lazyInstance.value) {
            IndexingProfile_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.userId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.admin);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.allowOptIn);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.allowOptOut);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.defaultEnabled);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.enabled);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.choice);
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
                BinTools.writeString(buffer, value.override);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.userId);
            BinTools.writeBool(writer, value.admin);
            BinTools.writeBool(writer, value.allowOptIn);
            BinTools.writeBool(writer, value.allowOptOut);
            BinTools.writeBool(writer, value.defaultEnabled);
            BinTools.writeBool(writer, value.enabled);
            BinTools.writeString(writer, value.choice);
            BinTools.writeString(writer, value.override);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingProfile {
        if (this !== IndexingProfile_UEBACodec .lazyInstance.value) {
            return IndexingProfile_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const userId = BinTools.readString(reader);
        const admin = BinTools.readBool(reader);
        const allowOptIn = BinTools.readBool(reader);
        const allowOptOut = BinTools.readBool(reader);
        const defaultEnabled = BinTools.readBool(reader);
        const enabled = BinTools.readBool(reader);
        const choice = BinTools.readString(reader);
        const override = BinTools.readString(reader);
        return new IndexingProfile(
            userId,
            admin,
            allowOptIn,
            allowOptOut,
            defaultEnabled,
            enabled,
            choice,
            override,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexingProfile_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IndexingProfile_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IndexingProfile'
    public baboonTypeIdentifier() {
        return IndexingProfile_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingProfile_UEBACodec())
    public static get instance(): IndexingProfile_UEBACodec {
        return IndexingProfile_UEBACodec.lazyInstance.value
    }
}