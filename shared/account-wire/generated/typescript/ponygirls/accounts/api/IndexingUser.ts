import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class IndexingUser implements BaboonGeneratedLatest {
    private readonly _userId: string;
    private readonly _displayName: string;
    private readonly _defaultEnabled: boolean;
    private readonly _enabled: boolean;
    private readonly _choice: string;
    private readonly _override: string;

    constructor(userId: string, displayName: string, defaultEnabled: boolean, enabled: boolean, choice: string, override: string) {
        this._userId = userId
        this._displayName = displayName
        this._defaultEnabled = defaultEnabled
        this._enabled = enabled
        this._choice = choice
        this._override = override
    }

    public get userId(): string {
        return this._userId;
    }
    public get displayName(): string {
        return this._displayName;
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
            displayName: this._displayName,
            defaultEnabled: this._defaultEnabled,
            enabled: this._enabled,
            choice: this._choice,
            override: this._override
        };
    }

    public with(overrides: {userId?: string; displayName?: string; defaultEnabled?: boolean; enabled?: boolean; choice?: string; override?: string}): IndexingUser {
        return new IndexingUser(
            'userId' in overrides ? overrides.userId! : this._userId,
            'displayName' in overrides ? overrides.displayName! : this._displayName,
            'defaultEnabled' in overrides ? overrides.defaultEnabled! : this._defaultEnabled,
            'enabled' in overrides ? overrides.enabled! : this._enabled,
            'choice' in overrides ? overrides.choice! : this._choice,
            'override' in overrides ? overrides.override! : this._override
        );
    }

    public static fromPlain(obj: {userId: string; displayName: string; defaultEnabled: boolean; enabled: boolean; choice: string; override: string}): IndexingUser {
        return new IndexingUser(
            obj.userId,
            obj.displayName,
            obj.defaultEnabled,
            obj.enabled,
            obj.choice,
            obj.override
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexingUser.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IndexingUser.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IndexingUser'
    public baboonTypeIdentifier() {
        return IndexingUser.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return IndexingUser.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return IndexingUser.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return IndexingUser.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingUser_JsonCodec {
        return IndexingUser_JsonCodec.instance
    }
    public static binCodec(): IndexingUser_UEBACodec {
        return IndexingUser_UEBACodec.instance
    }
}

export class IndexingUser_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingUser): unknown {
        if (this !== IndexingUser_JsonCodec.lazyInstance.value) {
          return IndexingUser_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "userId": value.userId,
            "displayName": value.displayName,
            "defaultEnabled": value.defaultEnabled,
            "enabled": value.enabled,
            "choice": value.choice,
            "override": value.override,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingUser {
        if (this !== IndexingUser_JsonCodec .lazyInstance.value) {
            return IndexingUser_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingUser (
            obj["userId"] as string,
            obj["displayName"] as string,
            obj["defaultEnabled"] as boolean,
            obj["enabled"] as boolean,
            obj["choice"] as string,
            obj["override"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexingUser_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IndexingUser_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IndexingUser'
    public baboonTypeIdentifier() {
        return IndexingUser_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingUser_JsonCodec())
    public static get instance(): IndexingUser_JsonCodec {
        return IndexingUser_JsonCodec.lazyInstance.value
    }
}

export class IndexingUser_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingUser, writer: BaboonBinWriter): void {
        if (this !== IndexingUser_UEBACodec.lazyInstance.value) {
            IndexingUser_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.displayName);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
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
            BinTools.writeString(writer, value.displayName);
            BinTools.writeBool(writer, value.defaultEnabled);
            BinTools.writeBool(writer, value.enabled);
            BinTools.writeString(writer, value.choice);
            BinTools.writeString(writer, value.override);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingUser {
        if (this !== IndexingUser_UEBACodec .lazyInstance.value) {
            return IndexingUser_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const userId = BinTools.readString(reader);
        const displayName = BinTools.readString(reader);
        const defaultEnabled = BinTools.readBool(reader);
        const enabled = BinTools.readBool(reader);
        const choice = BinTools.readString(reader);
        const override = BinTools.readString(reader);
        return new IndexingUser(
            userId,
            displayName,
            defaultEnabled,
            enabled,
            choice,
            override,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexingUser_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IndexingUser_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IndexingUser'
    public baboonTypeIdentifier() {
        return IndexingUser_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingUser_UEBACodec())
    public static get instance(): IndexingUser_UEBACodec {
        return IndexingUser_UEBACodec.lazyInstance.value
    }
}