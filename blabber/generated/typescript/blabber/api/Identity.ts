import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {VersionInfo, VersionInfo_JsonCodec} from './VersionInfo.js'

export class Identity implements BaboonGeneratedLatest {
    private readonly _userId: string;
    private readonly _userType: string;
    private readonly _displayName: string;
    private readonly _admin: boolean;
    private readonly _versions: VersionInfo;

    constructor(userId: string, userType: string, displayName: string, admin: boolean, versions: VersionInfo) {
        this._userId = userId
        this._userType = userType
        this._displayName = displayName
        this._admin = admin
        this._versions = versions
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
    public get admin(): boolean {
        return this._admin;
    }
    public get versions(): VersionInfo {
        return this._versions;
    }

    public toJSON(): Record<string, unknown> {
        return {
            userId: this._userId,
            userType: this._userType,
            displayName: this._displayName,
            admin: this._admin,
            versions: this._versions
        };
    }

    public with(overrides: {userId?: string; userType?: string; displayName?: string; admin?: boolean; versions?: VersionInfo}): Identity {
        return new Identity(
            'userId' in overrides ? overrides.userId! : this._userId,
            'userType' in overrides ? overrides.userType! : this._userType,
            'displayName' in overrides ? overrides.displayName! : this._displayName,
            'admin' in overrides ? overrides.admin! : this._admin,
            'versions' in overrides ? overrides.versions! : this._versions
        );
    }

    public static fromPlain(obj: {userId: string; userType: string; displayName: string; admin: boolean; versions: VersionInfo}): Identity {
        return new Identity(
            obj.userId,
            obj.userType,
            obj.displayName,
            obj.admin,
            obj.versions
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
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
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Identity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Identity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Identity.BaboonMinReaderVersions
    }
    public static jsonCodec(): Identity_JsonCodec {
        return Identity_JsonCodec.instance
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
            "admin": value.admin,
            "versions": VersionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.versions),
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
            obj["admin"] as boolean,
            VersionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["versions"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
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