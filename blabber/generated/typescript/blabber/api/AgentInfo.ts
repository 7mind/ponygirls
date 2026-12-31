import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class AgentInfo implements BaboonGeneratedLatest {
    private readonly _username: string;
    private readonly _hostname: string;
    private readonly _harness: string;
    private readonly _sessionId: string;
    private readonly _model: string;
    private readonly _effort: string;

    constructor(username: string, hostname: string, harness: string, sessionId: string, model: string, effort: string) {
        this._username = username
        this._hostname = hostname
        this._harness = harness
        this._sessionId = sessionId
        this._model = model
        this._effort = effort
    }

    public get username(): string {
        return this._username;
    }
    public get hostname(): string {
        return this._hostname;
    }
    public get harness(): string {
        return this._harness;
    }
    public get sessionId(): string {
        return this._sessionId;
    }
    public get model(): string {
        return this._model;
    }
    public get effort(): string {
        return this._effort;
    }

    public toJSON(): Record<string, unknown> {
        return {
            username: this._username,
            hostname: this._hostname,
            harness: this._harness,
            sessionId: this._sessionId,
            model: this._model,
            effort: this._effort
        };
    }

    public with(overrides: {username?: string; hostname?: string; harness?: string; sessionId?: string; model?: string; effort?: string}): AgentInfo {
        return new AgentInfo(
            'username' in overrides ? overrides.username! : this._username,
            'hostname' in overrides ? overrides.hostname! : this._hostname,
            'harness' in overrides ? overrides.harness! : this._harness,
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'model' in overrides ? overrides.model! : this._model,
            'effort' in overrides ? overrides.effort! : this._effort
        );
    }

    public static fromPlain(obj: {username: string; hostname: string; harness: string; sessionId: string; model: string; effort: string}): AgentInfo {
        return new AgentInfo(
            obj.username,
            obj.hostname,
            obj.harness,
            obj.sessionId,
            obj.model,
            obj.effort
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return AgentInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AgentInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AgentInfo'
    public baboonTypeIdentifier() {
        return AgentInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return AgentInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return AgentInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return AgentInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): AgentInfo_JsonCodec {
        return AgentInfo_JsonCodec.instance
    }
    public static binCodec(): AgentInfo_UEBACodec {
        return AgentInfo_UEBACodec.instance
    }
}

export class AgentInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: AgentInfo): unknown {
        if (this !== AgentInfo_JsonCodec.lazyInstance.value) {
          return AgentInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "username": value.username,
            "hostname": value.hostname,
            "harness": value.harness,
            "sessionId": value.sessionId,
            "model": value.model,
            "effort": value.effort,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): AgentInfo {
        if (this !== AgentInfo_JsonCodec .lazyInstance.value) {
            return AgentInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new AgentInfo (
            obj["username"] as string,
            obj["hostname"] as string,
            obj["harness"] as string,
            obj["sessionId"] as string,
            obj["model"] as string,
            obj["effort"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return AgentInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AgentInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AgentInfo'
    public baboonTypeIdentifier() {
        return AgentInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AgentInfo_JsonCodec())
    public static get instance(): AgentInfo_JsonCodec {
        return AgentInfo_JsonCodec.lazyInstance.value
    }
}

export class AgentInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: AgentInfo, writer: BaboonBinWriter): void {
        if (this !== AgentInfo_UEBACodec.lazyInstance.value) {
            AgentInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.username);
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
                BinTools.writeString(buffer, value.hostname);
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
                BinTools.writeString(buffer, value.harness);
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
                BinTools.writeString(buffer, value.sessionId);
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
                BinTools.writeString(buffer, value.model);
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
                BinTools.writeString(buffer, value.effort);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.username);
            BinTools.writeString(writer, value.hostname);
            BinTools.writeString(writer, value.harness);
            BinTools.writeString(writer, value.sessionId);
            BinTools.writeString(writer, value.model);
            BinTools.writeString(writer, value.effort);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): AgentInfo {
        if (this !== AgentInfo_UEBACodec .lazyInstance.value) {
            return AgentInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const username = BinTools.readString(reader);
        const hostname = BinTools.readString(reader);
        const harness = BinTools.readString(reader);
        const sessionId = BinTools.readString(reader);
        const model = BinTools.readString(reader);
        const effort = BinTools.readString(reader);
        return new AgentInfo(
            username,
            hostname,
            harness,
            sessionId,
            model,
            effort,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return AgentInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AgentInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AgentInfo'
    public baboonTypeIdentifier() {
        return AgentInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AgentInfo_UEBACodec())
    public static get instance(): AgentInfo_UEBACodec {
        return AgentInfo_UEBACodec.lazyInstance.value
    }
}