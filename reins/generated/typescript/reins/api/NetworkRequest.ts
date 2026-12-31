import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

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
    },
    binCodec(): NetworkRequest_UEBACodec {
        return NetworkRequest_UEBACodec.instance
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
    public static binCodec(): NetworkRequest_Status_UEBACodec {
        return NetworkRequest_Status_UEBACodec.instance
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

export class NetworkRequest_Status_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: NetworkRequest_Status, writer: BaboonBinWriter): void {
        if (this !== NetworkRequest_Status_UEBACodec.lazyInstance.value) {
            NetworkRequest_Status_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): NetworkRequest_Status {
        if (this !== NetworkRequest_Status_UEBACodec .lazyInstance.value) {
            return NetworkRequest_Status_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new NetworkRequest_Status(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkRequest_Status_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkRequest_Status_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#NetworkRequest]#Status'
    public baboonTypeIdentifier() {
        return NetworkRequest_Status_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonAdtTypeIdentifier() {
        return NetworkRequest_Status_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkRequest_Status_UEBACodec())
    public static get instance(): NetworkRequest_Status_UEBACodec {
        return NetworkRequest_Status_UEBACodec.lazyInstance.value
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
    public static binCodec(): NetworkRequest_Connect_UEBACodec {
        return NetworkRequest_Connect_UEBACodec.instance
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

export class NetworkRequest_Connect_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: NetworkRequest_Connect, writer: BaboonBinWriter): void {
        if (this !== NetworkRequest_Connect_UEBACodec.lazyInstance.value) {
            NetworkRequest_Connect_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.authKey);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.authKey);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): NetworkRequest_Connect {
        if (this !== NetworkRequest_Connect_UEBACodec .lazyInstance.value) {
            return NetworkRequest_Connect_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const authKey = BinTools.readString(reader);
        return new NetworkRequest_Connect(
            authKey,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkRequest_Connect_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkRequest_Connect_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#NetworkRequest]#Connect'
    public baboonTypeIdentifier() {
        return NetworkRequest_Connect_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonAdtTypeIdentifier() {
        return NetworkRequest_Connect_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkRequest_Connect_UEBACodec())
    public static get instance(): NetworkRequest_Connect_UEBACodec {
        return NetworkRequest_Connect_UEBACodec.lazyInstance.value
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
    public static binCodec(): NetworkRequest_Disconnect_UEBACodec {
        return NetworkRequest_Disconnect_UEBACodec.instance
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

export class NetworkRequest_Disconnect_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: NetworkRequest_Disconnect, writer: BaboonBinWriter): void {
        if (this !== NetworkRequest_Disconnect_UEBACodec.lazyInstance.value) {
            NetworkRequest_Disconnect_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): NetworkRequest_Disconnect {
        if (this !== NetworkRequest_Disconnect_UEBACodec .lazyInstance.value) {
            return NetworkRequest_Disconnect_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new NetworkRequest_Disconnect(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkRequest_Disconnect_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkRequest_Disconnect_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#NetworkRequest]#Disconnect'
    public baboonTypeIdentifier() {
        return NetworkRequest_Disconnect_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonAdtTypeIdentifier() {
        return NetworkRequest_Disconnect_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkRequest_Disconnect_UEBACodec())
    public static get instance(): NetworkRequest_Disconnect_UEBACodec {
        return NetworkRequest_Disconnect_UEBACodec.lazyInstance.value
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

export class NetworkRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: NetworkRequest, writer: BaboonBinWriter): void {
        if (this !== NetworkRequest_UEBACodec.lazyInstance.value) {
            NetworkRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof NetworkRequest_Status) {
                BinTools.writeByte(writer, 0);
                NetworkRequest_Status_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof NetworkRequest_Connect) {
                BinTools.writeByte(writer, 1);
                NetworkRequest_Connect_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof NetworkRequest_Disconnect) {
                BinTools.writeByte(writer, 2);
                NetworkRequest_Disconnect_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): NetworkRequest {
        if (this !== NetworkRequest_UEBACodec .lazyInstance.value) {
            return NetworkRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return NetworkRequest_Status_UEBACodec.instance.decode(ctx, reader)
                case 1: return NetworkRequest_Connect_UEBACodec.instance.decode(ctx, reader)
                case 2: return NetworkRequest_Disconnect_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonTypeIdentifier() {
        return NetworkRequest_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#NetworkRequest'
    public baboonAdtTypeIdentifier() {
        return NetworkRequest_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkRequest_UEBACodec())
    public static get instance(): NetworkRequest_UEBACodec {
        return NetworkRequest_UEBACodec.lazyInstance.value
    }
}