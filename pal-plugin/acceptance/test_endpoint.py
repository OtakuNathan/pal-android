"""Integration with installed Pal channel contracts; run outside Android-only CI."""
import asyncio
import json
from uuid import uuid4

import pytest
from websockets.legacy.client import connect
from websockets.exceptions import InvalidStatusCode

from pal.channel.contracts import ChannelStreamUpdate, EndpointConfig
from pal.shared import ChannelStreamUpdateKind
from android_companion.endpoint import CompanionEndpoint


def test_authenticated_channel_admission_and_final_reply_join(tmp_path):
    async def run():
        endpoint=CompanionEndpoint(endpoint=EndpointConfig("phone","android_companion","phone:fixture"),data_root=tmp_path,
                                   binding_metadata={"bind_host":"127.0.0.1","bind_port":0})
        await endpoint.start_async()
        port=endpoint._server.sockets[0].getsockname()[1]
        url=f"ws://127.0.0.1:{port}/v1/channel"
        try:
            with pytest.raises(InvalidStatusCode):
                async with connect(url):
                    pass
            token=(tmp_path/"token").read_text()
            async with connect(url,extra_headers={"Authorization":"Bearer "+token}) as ws:
                await ws.send(json.dumps({"v":1,"type":"hello","device_id":str(uuid4())}))
                assert json.loads(await ws.recv())["type"]=="history"
                client_id=str(uuid4())
                packet={"v":1,"type":"input","input_id":client_id,"text":"only one input","source":"voice"}
                await ws.send(json.dumps(packet));queued=json.loads(await ws.recv());assert queued["type"]=="queued"
                await ws.send(json.dumps(packet));duplicate=json.loads(await ws.recv());assert duplicate["duplicate"] is True
                assert len(endpoint.mailbox.peek_all())==1
                request=queued["request_id"];handle=endpoint.build_response_handle(reply_target={"request_id":request})
                common={"endpoint_id":"phone","reply_target":{"request_id":request},"turn_id":"turn-fixture"}
                endpoint.on_core_event("turn.start",common)
                assert json.loads(await ws.recv())["type"]=="admitted"
                endpoint.send_stream_update(handle,ChannelStreamUpdate(kind=ChannelStreamUpdateKind.TEXT_DELTA,text="progress"))
                endpoint.send_stream_update(handle,ChannelStreamUpdate(kind=ChannelStreamUpdateKind.DONE,finish_reason="tool_calls"))
                endpoint.send_stream_update(handle,ChannelStreamUpdate(kind=ChannelStreamUpdateKind.TEXT_DELTA,text="final answer"))
                endpoint.on_core_event("turn.end",{**common,"status":"success"})
                with pytest.raises(asyncio.TimeoutError):
                    await asyncio.wait_for(ws.recv(),.05)
                endpoint.send_stream_update(handle,ChannelStreamUpdate(kind=ChannelStreamUpdateKind.DONE,finish_reason="stop"))
                reply=json.loads(await asyncio.wait_for(ws.recv(),2))
                assert reply["type"]=="reply" and reply["text"]=="final answer"
                assert reply["input_ids"]==[client_id]
                assert endpoint.inspect_health()["pending_inputs"]==0
                # A historical final delivery can be ACKed independently of new input.
                await ws.send(json.dumps({"v":1,"type":"ack","delivery_id":reply["delivery_id"]}))
                await asyncio.sleep(.02)
                assert reply["delivery_id"] not in endpoint._journal.pending
        finally:
            await endpoint.stop_async()
    asyncio.run(run())


def test_cross_endpoint_interjection_is_routed_without_invented_reply(tmp_path):
    async def run():
        endpoint=CompanionEndpoint(endpoint=EndpointConfig("phone","android_companion","phone:fixture"),data_root=tmp_path,
                                   binding_metadata={"bind_host":"127.0.0.1","bind_port":0})
        await endpoint.start_async()
        try:
            port=endpoint._server.sockets[0].getsockname()[1]
            async with connect(f"ws://127.0.0.1:{port}/v1/channel",extra_headers={"Authorization":"Bearer "+(tmp_path/"token").read_text()}) as ws:
                await ws.send(json.dumps({"v":1,"type":"hello","device_id":str(uuid4())}));await ws.recv()
                value={"v":1,"type":"input","input_id":str(uuid4()),"text":"interjection","source":"voice"}
                await ws.send(json.dumps(value));queued=json.loads(await ws.recv())
                endpoint.on_core_event("turn.input_admitted",{"endpoint_id":"phone","request_id":queued["request_id"],"reply_request_id":"owner","reply_endpoint_id":"another","turn_id":"t"})
                routed=json.loads(await ws.recv());assert routed["type"]=="routed";assert routed["input_id"]==value["input_id"]
                assert not endpoint._requests
        finally:
            await endpoint.stop_async()
    asyncio.run(run())


def test_generation_transfer_retains_reply_join_without_class_identity(tmp_path):
    from android_companion.turns import ReplyJoin, TextDelta
    config=EndpointConfig("phone","android_companion","phone:fixture")
    previous=CompanionEndpoint(endpoint=config,data_root=tmp_path)
    joined=ReplyJoin(inputs={str(uuid4())},turn_id="turn")
    joined.accept(TextDelta("answer"))
    previous._joins["request"]=joined
    previous._requests["request"]=next(iter(joined.inputs))
    # JSON roundtrip models a retired plugin generation: no old instances remain.
    state=json.loads(json.dumps(previous.export_transport_pending_state()))
    replacement=CompanionEndpoint(endpoint=config,data_root=tmp_path)
    replacement.import_transport_pending_state(state)
    previous.clear_transport_pending_state()
    assert not previous._joins
    assert replacement._joins["request"].partial=="answer"
    assert replacement._joins["request"].inputs==joined.inputs
