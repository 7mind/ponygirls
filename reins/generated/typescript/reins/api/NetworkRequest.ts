import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'

export type NetworkRequest = NetworkRequest_Status | NetworkRequest_Connect | NetworkRequest_Disconnect

export const NetworkRequest = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'reins.api',
    BaboonTypeIdentifier: 'reins.api/:#NetworkRequest',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'reins.api/:#NetworkRequest',
    jsonCodec(): NetworkRequest_JsonCodec {
        return NetworkRequest_JsonCodec.instance
    }
} as const

export class NetworkRequest_Status implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#NetworkRequest]#Status' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): NetworkRequest_Status {
        return new NetworkRequest_Status(
            
        );
    }

    public static fromPlain(obj: {}): NetworkRequest_Status {
        return new NetworkRequest_Status(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkRequest_Status.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkRequest_Status.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#NetworkRequest]#Status'
    public baboonTypeIdentifier() {
        return NetworkRequest_Status.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return NetworkRequest_Status.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return NetworkRequest_Status.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return NetworkRequest_Status.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonAdtTypeIdentifier() {
        return NetworkRequest_Status.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): NetworkRequest_Status_JsonCodec {
        return NetworkRequest_Status_JsonCodec.instance
    }
}

export class NetworkRequest_Status_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: NetworkRequest_Status): unknown {
        if (this !== NetworkRequest_Status_JsonCodec.lazyInstance.value) {
          return NetworkRequest_Status_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): NetworkRequest_Status {
        if (this !== NetworkRequest_Status_JsonCodec .lazyInstance.value) {
            return NetworkRequest_Status_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new NetworkRequest_Status (
            
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkRequest_Status_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkRequest_Status_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#NetworkRequest]#Status'
    public baboonTypeIdentifier() {
        return NetworkRequest_Status_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonAdtTypeIdentifier() {
        return NetworkRequest_Status_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkRequest_Status_JsonCodec())
    public static get instance(): NetworkRequest_Status_JsonCodec {
        return NetworkRequest_Status_JsonCodec.lazyInstance.value
    }
}

export class NetworkRequest_Connect implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#NetworkRequest]#Connect' as const;
    private readonly _authKey: string;

    constructor(authKey: string) {
        this._authKey = authKey
    }

    public get authKey(): string {
        return this._authKey;
    }

    public toJSON(): Record<string, unknown> {
        return {
            authKey: this._authKey
        };
    }

    public with(overrides: {authKey?: string}): NetworkRequest_Connect {
        return new NetworkRequest_Connect(
            'authKey' in overrides ? overrides.authKey! : this._authKey
        );
    }

    public static fromPlain(obj: {authKey: string}): NetworkRequest_Connect {
        return new NetworkRequest_Connect(
            obj.authKey
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkRequest_Connect.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkRequest_Connect.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#NetworkRequest]#Connect'
    public baboonTypeIdentifier() {
        return NetworkRequest_Connect.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return NetworkRequest_Connect.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return NetworkRequest_Connect.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return NetworkRequest_Connect.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonAdtTypeIdentifier() {
        return NetworkRequest_Connect.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): NetworkRequest_Connect_JsonCodec {
        return NetworkRequest_Connect_JsonCodec.instance
    }
}

export class NetworkRequest_Connect_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: NetworkRequest_Connect): unknown {
        if (this !== NetworkRequest_Connect_JsonCodec.lazyInstance.value) {
          return NetworkRequest_Connect_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "authKey": value.authKey,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): NetworkRequest_Connect {
        if (this !== NetworkRequest_Connect_JsonCodec .lazyInstance.value) {
            return NetworkRequest_Connect_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new NetworkRequest_Connect (
            obj["authKey"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkRequest_Connect_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkRequest_Connect_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#NetworkRequest]#Connect'
    public baboonTypeIdentifier() {
        return NetworkRequest_Connect_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonAdtTypeIdentifier() {
        return NetworkRequest_Connect_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkRequest_Connect_JsonCodec())
    public static get instance(): NetworkRequest_Connect_JsonCodec {
        return NetworkRequest_Connect_JsonCodec.lazyInstance.value
    }
}

export class NetworkRequest_Disconnect implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#NetworkRequest]#Disconnect' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): NetworkRequest_Disconnect {
        return new NetworkRequest_Disconnect(
            
        );
    }

    public static fromPlain(obj: {}): NetworkRequest_Disconnect {
        return new NetworkRequest_Disconnect(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkRequest_Disconnect.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkRequest_Disconnect.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#NetworkRequest]#Disconnect'
    public baboonTypeIdentifier() {
        return NetworkRequest_Disconnect.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return NetworkRequest_Disconnect.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return NetworkRequest_Disconnect.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return NetworkRequest_Disconnect.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonAdtTypeIdentifier() {
        return NetworkRequest_Disconnect.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): NetworkRequest_Disconnect_JsonCodec {
        return NetworkRequest_Disconnect_JsonCodec.instance
    }
}

export class NetworkRequest_Disconnect_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: NetworkRequest_Disconnect): unknown {
        if (this !== NetworkRequest_Disconnect_JsonCodec.lazyInstance.value) {
          return NetworkRequest_Disconnect_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): NetworkRequest_Disconnect {
        if (this !== NetworkRequest_Disconnect_JsonCodec .lazyInstance.value) {
            return NetworkRequest_Disconnect_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new NetworkRequest_Disconnect (
            
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkRequest_Disconnect_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkRequest_Disconnect_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#NetworkRequest]#Disconnect'
    public baboonTypeIdentifier() {
        return NetworkRequest_Disconnect_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonAdtTypeIdentifier() {
        return NetworkRequest_Disconnect_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkRequest_Disconnect_JsonCodec())
    public static get instance(): NetworkRequest_Disconnect_JsonCodec {
        return NetworkRequest_Disconnect_JsonCodec.lazyInstance.value
    }
}


export class NetworkRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: NetworkRequest): unknown {
        if (this !== NetworkRequest_JsonCodec.lazyInstance.value) {
          return NetworkRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof NetworkRequest_Status) {
                return { "Status": NetworkRequest_Status_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof NetworkRequest_Connect) {
                return { "Connect": NetworkRequest_Connect_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof NetworkRequest_Disconnect) {
                return { "Disconnect": NetworkRequest_Disconnect_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): NetworkRequest {
        if (this !== NetworkRequest_JsonCodec .lazyInstance.value) {
            return NetworkRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Status": return NetworkRequest_Status_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Connect": return NetworkRequest_Connect_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Disconnect": return NetworkRequest_Disconnect_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonTypeIdentifier() {
        return NetworkRequest_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonAdtTypeIdentifier() {
        return NetworkRequest_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkRequest_JsonCodec())
    public static get instance(): NetworkRequest_JsonCodec {
        return NetworkRequest_JsonCodec.lazyInstance.value
    }
}