import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Limits, Limits_JsonCodec, Limits_UEBACodec} from './Limits.js'
import {VersionInfo, VersionInfo_JsonCodec, VersionInfo_UEBACodec} from './VersionInfo.js'

export class Identity implements BaboonGeneratedLatest {
    private readonly _userId: string;
    private readonly _userType: string;
    private readonly _displayName: string;
    private readonly _tokenId: string;
    private readonly _browser: boolean;
    private readonly _actor: string;
    private readonly _admin: boolean;
    private readonly _versions: VersionInfo;
    private readonly _limits: Limits;

    constructor(userId: string, userType: string, displayName: string, tokenId: string, browser: boolean, actor: string, admin: boolean, versions: VersionInfo, limits: Limits) {
        this._userId = userId
        this._userType = userType
        this._displayName = displayName
        this._tokenId = tokenId
        this._browser = browser
        this._actor = actor
        this._admin = admin
        this._versions = versions
        this._limits = limits
    }

    public get userId(): string {
        return this._userId;
    }
    public get userType(): string {
        return this._userType;
    }
    public get displayName(): string {
        return this._displayName;
    }
    public get tokenId(): string {
        return this._tokenId;
    }
    public get browser(): boolean {
        return this._browser;
    }
    public get actor(): string {
        return this._actor;
    }
    public get admin(): boolean {
        return this._admin;
    }
    public get versions(): VersionInfo {
        return this._versions;
    }
    public get limits(): Limits {
        return this._limits;
    }

    public toJSON(): Record<string, unknown> {
        return {
            userId: this._userId,
            userType: this._userType,
            displayName: this._displayName,
            tokenId: this._tokenId,
            browser: this._browser,
            actor: this._actor,
            admin: this._admin,
            versions: this._versions,
            limits: this._limits
        };
    }

    public with(overrides: {userId?: string; userType?: string; displayName?: string; tokenId?: string; browser?: boolean; actor?: string; admin?: boolean; versions?: VersionInfo; limits?: Limits}): Identity {
        return new Identity(
            'userId' in overrides ? overrides.userId! : this._userId,
            'userType' in overrides ? overrides.userType! : this._userType,
            'displayName' in overrides ? overrides.displayName! : this._displayName,
            'tokenId' in overrides ? overrides.tokenId! : this._tokenId,
            'browser' in overrides ? overrides.browser! : this._browser,
            'actor' in overrides ? overrides.actor! : this._actor,
            'admin' in overrides ? overrides.admin! : this._admin,
            'versions' in overrides ? overrides.versions! : this._versions,
            'limits' in overrides ? overrides.limits! : this._limits
        );
    }

    public static fromPlain(obj: {userId: string; userType: string; displayName: string; tokenId: string; browser: boolean; actor: string; admin: boolean; versions: VersionInfo; limits: Limits}): Identity {
        return new Identity(
            obj.userId,
            obj.userType,
            obj.displayName,
            obj.tokenId,
            obj.browser,
            obj.actor,
            obj.admin,
            obj.versions,
            obj.limits
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Identity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Identity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return Identity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return Identity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return Identity.BaboonMinReaderVersions
    }
    public static jsonCodec(): Identity_JsonCodec {
        return Identity_JsonCodec.instance
    }
    public static binCodec(): Identity_UEBACodec {
        return Identity_UEBACodec.instance
    }
}

export class Identity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Identity): unknown {
        if (this !== Identity_JsonCodec.lazyInstance.value) {
          return Identity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "userId": value.userId,
            "userType": value.userType,
            "displayName": value.displayName,
            "tokenId": value.tokenId,
            "browser": value.browser,
            "actor": value.actor,
            "admin": value.admin,
            "versions": VersionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.versions),
            "limits": Limits_JsonCodec.instance.encode(BaboonCodecContext.Default, value.limits),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Identity {
        if (this !== Identity_JsonCodec .lazyInstance.value) {
            return Identity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Identity (
            obj["userId"] as string,
            obj["userType"] as string,
            obj["displayName"] as string,
            obj["tokenId"] as string,
            obj["browser"] as boolean,
            obj["actor"] as string,
            obj["admin"] as boolean,
            VersionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["versions"]),
            Limits_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["limits"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Identity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Identity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity_JsonCodec.BaboonTypeIdentifier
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
                BinTools.writeString(buffer, value.userType);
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.tokenId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.browser);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.actor);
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                VersionInfo_UEBACodec.instance.encode(ctx, value.versions, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Limits_UEBACodec.instance.encode(ctx, value.limits, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 41)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.userId);
            BinTools.writeString(writer, value.userType);
            BinTools.writeString(writer, value.displayName);
            BinTools.writeString(writer, value.tokenId);
            BinTools.writeBool(writer, value.browser);
            BinTools.writeString(writer, value.actor);
            BinTools.writeBool(writer, value.admin);
            VersionInfo_UEBACodec.instance.encode(ctx, value.versions, writer);
            Limits_UEBACodec.instance.encode(ctx, value.limits, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Identity {
        if (this !== Identity_UEBACodec .lazyInstance.value) {
            return Identity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const userId = BinTools.readString(reader);
        const userType = BinTools.readString(reader);
        const displayName = BinTools.readString(reader);
        const tokenId = BinTools.readString(reader);
        const browser = BinTools.readBool(reader);
        const actor = BinTools.readString(reader);
        const admin = BinTools.readBool(reader);
        const versions = VersionInfo_UEBACodec.instance.decode(ctx, reader);
        const limits = Limits_UEBACodec.instance.decode(ctx, reader);
        return new Identity(
            userId,
            userType,
            displayName,
            tokenId,
            browser,
            actor,
            admin,
            versions,
            limits,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Identity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Identity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_UEBACodec())
    public static get instance(): Identity_UEBACodec {
        return Identity_UEBACodec.lazyInstance.value
    }
}