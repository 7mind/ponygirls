import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum RequestTransport {
    Bearer = "Bearer",
    Cookie = "Cookie",
    Internal = "Internal"
}

export const RequestTransport_values: ReadonlyArray<RequestTransport> = [
    RequestTransport.Bearer,
    RequestTransport.Cookie,
    RequestTransport.Internal
] as const;

export function RequestTransport_parse(s: string): RequestTransport {
    const found = RequestTransport_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown RequestTransport variant: " + s);
    }
    return found;
}

export class RequestTransport_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RequestTransport): unknown {
        if (this !== RequestTransport_JsonCodec.lazyInstance.value) {
          return RequestTransport_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RequestTransport {
        if (this !== RequestTransport_JsonCodec .lazyInstance.value) {
            return RequestTransport_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return RequestTransport_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RequestTransport_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RequestTransport_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#RequestTransport'
    public baboonTypeIdentifier() {
        return RequestTransport_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RequestTransport_JsonCodec())
    public static get instance(): RequestTransport_JsonCodec {
        return RequestTransport_JsonCodec.lazyInstance.value
    }
}

export class RequestTransport_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RequestTransport, writer: BaboonBinWriter): void {
        if (this !== RequestTransport_UEBACodec.lazyInstance.value) {
            RequestTransport_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Bearer": BinTools.writeByte(writer, 0); break;
                case "Cookie": BinTools.writeByte(writer, 1); break;
                case "Internal": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RequestTransport {
        if (this !== RequestTransport_UEBACodec .lazyInstance.value) {
            return RequestTransport_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Bearer" as RequestTransport;
                case 1: return "Cookie" as RequestTransport;
                case 2: return "Internal" as RequestTransport;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RequestTransport_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RequestTransport_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#RequestTransport'
    public baboonTypeIdentifier() {
        return RequestTransport_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RequestTransport_UEBACodec())
    public static get instance(): RequestTransport_UEBACodec {
        return RequestTransport_UEBACodec.lazyInstance.value
    }
}